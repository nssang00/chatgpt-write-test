// Included by shm_ipc.cpp after the B8 platform/mapping infrastructure.
// v10b: indexed per-publisher/subscriber receipts and bounded subscriber
// ticket mailbox. An atomic ticket is the sole queue commit point; a receipt
// is the source of truth for data lifetime. No cross-process metadata mutex.
// Initialization still uses B8's OS init lock; endpoint reclamation uses
// per-slot nonblocking kernel leases, never a topic-wide recovery lock.

enum : uint64_t { B9Queued=1, B9Held=2 };
uint64_t receipt_value(uint32_t epoch,uint64_t state) { return (uint64_t(epoch)<<2)|state; }
uint32_t receipt_epoch(uint64_t r) { return uint32_t(r>>2); }
uint64_t ticket_value(uint32_t epoch,uint32_t chunk) { return (uint64_t(epoch)<<32)|(uint64_t(chunk)+1); }
uint32_t ticket_epoch(uint64_t t) { return uint32_t(t>>32); }
uint32_t ticket_chunk(uint64_t t) { return uint32_t(t)-1; }

bool active_generation(ChannelImpl* im,uint32_t slot,uint32_t epoch) {
  return im->hdr->sub_slots[slot].load(kSC)==detail::pack_slot(epoch,kSlotActive);
}

// POSIX fcntl locks belong to the process, not the fd. Serialize local
// lease acquisition/release and keep a local registry so never open/close a
// second fd for an owned slot. Windows named mutexes are thread-affine.
bool lease_slot(ChannelImpl* im,bool pub,uint32_t s,os::SlotLock& lock) {
  std::lock_guard<std::mutex> guard(registry_mutex());
  OwnedMasks& m=registry_map()[im->name];
  uint64_t& mask=pub?m.pub_mask:m.sub_mask;
  const uint64_t bit=1ULL<<s;
  if(mask&bit) return false;
  if(!lock.try_acquire(im->name,pub,s)) {
    if(!m.pub_mask&&!m.sub_mask) registry_map().erase(im->name);
    return false;
  }
  mask|=bit; return true;
}
void unlease_slot(ChannelImpl* im,bool pub,uint32_t s,os::SlotLock& lock) {
  std::lock_guard<std::mutex> guard(registry_mutex());
  lock.release();
  auto it=registry_map().find(im->name);
  if(it==registry_map().end()) return;
  uint64_t& mask=pub?it->second.pub_mask:it->second.sub_mask;
  mask&=~(1ULL<<s);
  if(!it->second.pub_mask&&!it->second.sub_mask) registry_map().erase(it);
}
struct LeaseGuard {
  ChannelImpl* im; bool pub; uint32_t slot; os::SlotLock lock;
  bool held;
  LeaseGuard(ChannelImpl* i,bool p,uint32_t s):im(i),pub(p),slot(s),held(lease_slot(i,p,s,lock)){}
  ~LeaseGuard(){if(held)unlease_slot(im,pub,slot,lock);}
  void transfer(os::SlotLock& dest) { dest.move_from(lock); held=false; }
};

// Only a holder of the publisher's OS lease mutates its chunk phase. Reader
// release only changes its own receipt. A stale reference from a confirmed
// dead/detached generation cannot pin the new generation's storage.
bool live_receipts(ChannelImpl* im,ChunkDesc* d,bool clear) {
  bool live=false;
  for(uint32_t s=0;s<kMaxSubscribers;++s) {
    uint64_t r=d->receipt[s].load(kSC);
    if(!r)continue;
    const uint32_t epoch=receipt_epoch(r);
    if(active_generation(im,s,epoch)) live=true;
    else if(clear) d->receipt[s].compare_exchange_strong(r,0,kSC);
  }
  return live;
}
bool visible_ticket(ChannelImpl* im,uint32_t s,uint32_t epoch,uint32_t idx) {
  const auto wanted=ticket_value(epoch,idx);
  auto* cells=im->ring_cells(s);
  for(uint32_t i=0;i<im->options.ring_capacity;++i)
    if(cells[i].ticket.load(kSC)==wanted)return true;
  return false;
}
void sweep_publisher(ChannelImpl* im,uint32_t slot,bool exited,Channel::ReclaimReport* rep=nullptr) {
  const uint32_t base=slot*im->slot_capacity(), end=base+im->slot_capacity();
  for(uint32_t i=base;i<end;++i) {
    auto* d=im->chunk_desc(i);
    const uint64_t state=d->state_owner.load(kSC);
    const uint32_t phase=detail::chunk_state(state);
    if(phase==kChunkLoaned && exited) {
      d->state_owner.store(detail::pack_chunk(kChunkFree,kOwnerNone),kSC);
      if(rep)++rep->reclaimed_loaned_chunks;
      continue;
    }
    if(phase!=kChunkPublished)continue;
    if(exited) {
      // With writer irrevocably stopped, a queued receipt without visible
      // ticket is an incomplete publish. A live consumer must first CAS
      // Queued->Held before clearing its ticket. Recovery cannot clear Held.
      for(uint32_t s=0;s<kMaxSubscribers;++s) {
        uint64_t q=d->receipt[s].load(kSC);
        if((q&3)==B9Queued && !visible_ticket(im,s,receipt_epoch(q),i)) {
          if(d->receipt[s].compare_exchange_strong(q,0,kSC) && rep)++rep->cleared_reader_bits;
        }
      }
    }
    if(!live_receipts(im,d,true)) {
      d->state_owner.store(detail::pack_chunk(kChunkFree,kOwnerNone),kSC);
      if(rep)++rep->freed_published_chunks;
    }
  }
}
void retire_subscriber(ChannelImpl* im,uint32_t s,uint32_t epoch,Channel::ReclaimReport* rep=nullptr) {
  // Caller owns the exclusive subscriber lease: the old consumer cannot run.
  const auto previous=im->hdr->sub_slots[s].exchange(detail::pack_slot(epoch,kSlotFree),kSC);
  if(detail::slot_state(previous)!=kSlotFree) NMIPC_FAULT("b9_sub_unadvertised");
  auto* cells=im->ring_cells(s);
  for(uint32_t i=0;i<im->options.ring_capacity;++i) {
    uint64_t t=cells[i].ticket.load(kSC);
    if(t && ticket_epoch(t)==epoch) cells[i].ticket.compare_exchange_strong(t,0,kSC);
  }
  for(uint32_t i=0;i<im->options.num_chunks;++i) {
    auto& pin=im->chunk_desc(i)->receipt[s];
    uint64_t r=pin.load(kSC);
    if(r && receipt_epoch(r)==epoch && pin.compare_exchange_strong(r,0,kSC)) {
      if(rep)++rep->cleared_reader_bits;
      NMIPC_FAULT("b9_reclaim_pin");
    }
  }
}
void retire_publisher(ChannelImpl* im,uint32_t s,uint32_t epoch,Channel::ReclaimReport* rep=nullptr) {
  // Keep slot non-active, but do not permit new owner until lease released.
  im->hdr->pub_slots[s].store(detail::pack_slot(epoch,kSlotClaimed),kSC);
  NMIPC_FAULT("b9_pub_retired");
  sweep_publisher(im,s,true,rep);
  im->hdr->pub_slots[s].store(detail::pack_slot(epoch,kSlotFree),kSC);
}
Channel::ReclaimReport reclaim_impl(ChannelImpl* im) {
  Channel::ReclaimReport rep;
  if(!im||!im->is_open())return rep;
  for(uint32_t s=0;s<kMaxSubscribers;++s) {
    if(detail::slot_state(im->hdr->sub_slots[s].load(kSC))==kSlotFree)continue;
    LeaseGuard lease(im,false,s); if(!lease.held)continue;
    const auto v=im->hdr->sub_slots[s].load(kSC);
    if(detail::slot_state(v)!=kSlotFree) {
      ++rep.dead_subscribers; retire_subscriber(im,s,detail::slot_epoch(v),&rep);
    }
  }
  for(uint32_t p=0;p<kMaxPublishers;++p) {
    // Free slots can retain committed samples after a publisher exited.
    // Acquiring a lease gives exclusive authority to collect released ones.
    LeaseGuard lease(im,true,p); if(!lease.held)continue;
    const auto v=im->hdr->pub_slots[p].load(kSC);
    if(detail::slot_state(v)!=kSlotFree) {
      ++rep.dead_publishers; retire_publisher(im,p,detail::slot_epoch(v),&rep);
    } else sweep_publisher(im,p,true,&rep);
  }
  return rep;
}

Channel::Stats stats_impl(const ChannelImpl* im) {
  Channel::Stats s;
  if(!im||!im->is_open())return s;
  auto* h=im->hdr;
  for(uint32_t i=0;i<im->options.num_chunks;++i) {
    auto* d=im->chunk_desc(i);
    const uint32_t st=detail::chunk_state(d->state_owner.load(kSC));
    if(st==kChunkLoaned)++s.loaned_chunks;
    else if(st==kChunkPublished && live_receipts(const_cast<ChannelImpl*>(im),d,false))++s.published_chunks;
    else ++s.free_chunks;
  }
  for(uint32_t i=0;i<kMaxPublishers;++i) {
    if(detail::slot_state(h->pub_slots[i].load(kSC))==kSlotActive)++s.active_publishers;
    s.activated_chunks+=h->activated_chunks[i].load(kSC);
  }
  for(uint32_t i=0;i<kMaxSubscribers;++i)
    if(detail::slot_state(h->sub_slots[i].load(kSC))==kSlotActive)++s.active_subscribers;
  s.total_published=h->publish_seq.load(kSC);
#ifdef _WIN32
  s.data_segments=kMaxPublishers;
#else
  s.data_segments=popcount64(h->data_ready_mask.load(kSC));
#endif
  std::lock_guard<std::mutex> guard(im->reader_cache->mutex);
  for(uint32_t i=0;i<kMaxPublishers;++i) {
    if(im->reader(i).is_open())++s.local_data_mappings;
#ifdef _WIN32
    if(im->reader(i).has_handle())++s.local_data_handles;
#endif
  }
  if(im->writable.is_open())++s.local_data_mappings;
#ifdef _WIN32
  if(im->writable.has_handle())++s.local_data_handles;
#endif
  return s;
}

bool claim_endpoint(ChannelImpl* im,bool pub,uint32_t& slot,uint32_t& epoch,os::SlotLock& lock,
                    uint32_t depth=0) {
  const uint32_t limit=pub?kMaxPublishers:kMaxSubscribers;
  auto* slots=pub?im->hdr->pub_slots:im->hdr->sub_slots;
  auto& hint=pub?im->hdr->pub_slot_hint:im->hdr->sub_slot_hint;
  const uint32_t start=hint.fetch_add(1,kSC)%limit;
  for(uint32_t i=0;i<limit;++i) {
    const uint32_t s=(start+i)%limit;
    LeaseGuard lease(im,pub,s); if(!lease.held)continue;
    const auto v=slots[s].load(kSC);
    const uint32_t old=detail::slot_epoch(v);
    // 24-bit publisher owner token; never wrap a generation (fail closed).
    if(old>=0xFFFFFFu)continue;
    if(pub) {
      if(detail::slot_state(v)!=kSlotFree)retire_publisher(im,s,old);
      else sweep_publisher(im,s,true);
    } else retire_subscriber(im,s,old);
    epoch=old+1;
    slots[s].store(detail::pack_slot(epoch,kSlotClaimed),kSC);
    if(pub) {
      NMIPC_FAULT("b9_pub_claimed");
      const uint64_t bit=1ULL<<s;
      const bool ready=(im->hdr->data_ready_mask.load(kSC)&bit)!=0;
      if(!im->map_writer(s,ready)) {
        slots[s].store(detail::pack_slot(epoch,kSlotFree),kSC);
        return false;
      }
      NMIPC_FAULT("b9_pub_mapped");
      im->hdr->data_ready_mask.fetch_or(bit,kSC);
    } else {
      NMIPC_FAULT("b9_sub_claimed");
      auto* rm=im->ring_meta(s);
      rm->depth_limit.store(depth,kSC);
      rm->received.store(0,kSC); rm->dropped.store(0,kSC);
    }
    slots[s].store(detail::pack_slot(epoch,kSlotActive),kSC);
    slot=s; lease.transfer(lock); return true;
  }
  im->last_error=pub?"no free publisher slot":"no free subscriber slot";
  return false;
}

} // anonymous namespace

Channel::Channel():impl_(new ChannelImpl()){}
Channel::~Channel(){close();delete impl_;}
bool Channel::open(const std::string& n,const ChannelOptions& o){close();return open_channel(impl_,n,o);}
void Channel::close(){close_channel(impl_);}
bool Channel::is_open()const{return impl_&&impl_->is_open();}
const std::string& Channel::name()const{return impl_->name;}
const std::string& Channel::last_error()const{return impl_->last_error;}
ChannelOptions Channel::effective_options()const{return is_open()?impl_->options:ChannelOptions();}
Channel::Stats Channel::stats()const{return stats_impl(impl_);}
Channel::ReclaimReport Channel::reclaim_dead_peers(){return reclaim_impl(impl_);}
Channel::ReclaimReport Channel::reclaim(const std::string& n){
  Channel c;if(!c.open(n))return ReclaimReport();return c.reclaim_dead_peers();
}
bool Channel::destroy(const std::string& n){
  const auto shm=detail::shm_name_for_channel(n);
  bool ok=os::SharedMemory::unlink(shm);
#ifndef _WIN32
  for(uint32_t i=0;i<kMaxPublishers;++i)
    if(!os::SharedMemory::unlink_data(shm+"_data_"+std::to_string(i)))ok=false;
  std::remove(detail::lock_path_for_channel(n,"init").c_str());
  for(uint32_t i=0;i<kMaxPublishers;++i)
    std::remove(detail::lock_path_for_channel(n,("pub_"+std::to_string(i)).c_str()).c_str());
  for(uint32_t i=0;i<kMaxSubscribers;++i)
    std::remove(detail::lock_path_for_channel(n,("sub_"+std::to_string(i)).c_str()).c_str());
#endif
  return ok;
}
struct PublisherImpl{
  ChannelImpl channel; std::string last_error;
  uint32_t slot=kInvalidSlot,epoch=0,token=kOwnerNone,hint=0,operations=0;
  os::SlotLock lock; bool open=false;
};
Publisher::Publisher():impl_(new PublisherImpl()){}
Publisher::~Publisher(){close();delete impl_;}
bool Publisher::open(const std::string& n,const ChannelOptions& o){
  close();auto& i=*impl_;
  if(!open_channel(&i.channel,n,o)||!claim_endpoint(&i.channel,true,i.slot,i.epoch,i.lock)){
    i.last_error=i.channel.last_error;close_channel(&i.channel);return false;
  }
  i.token=detail::make_owner_token(i.slot,i.epoch);i.open=true;i.last_error.clear();return true;
}
void Publisher::close(){
  auto& i=*impl_;
  if(i.open){
    retire_publisher(&i.channel,i.slot,i.epoch);
    unlease_slot(&i.channel,true,i.slot,i.lock);
    i.open=false;close_channel(&i.channel);
  }
  i.slot=kInvalidSlot;i.token=kOwnerNone;
}
bool Publisher::is_open()const{return impl_->open;}
const std::string& Publisher::last_error()const{return impl_->last_error;}
uint32_t Publisher::slot()const{return is_open()?impl_->slot:kInvalidSlot;}

uint32_t Publisher::borrow_sized(uint32_t bytes){
  auto& i=*impl_;auto* im=&i.channel;
  if(!i.open){i.last_error="publisher not open";return kInvalidChunk;}
  i.last_error.clear();
  if(bytes>im->options.chunk_size){i.last_error="payload exceeds topic capacity";return kInvalidChunk;}
  const uint32_t cap=im->options.publisher_chunk_limit,base=i.slot*im->slot_capacity();
  const uint64_t stride=chunk_stride(im->options.chunk_size);
  const uint32_t batch=uint32_t(stride>=65536?1:65536/stride);
  // Bounded maintenance, no blocking on a foreign endpoint's lease.
  if((++i.operations&255u)==0)reclaim_impl(im);
  for(int attempt=0;attempt<3;++attempt){
    sweep_publisher(im,i.slot,false);
    const uint32_t active=im->hdr->activated_chunks[i.slot].load(kSC);
    if(active>cap){i.last_error="invalid activated count";return kInvalidChunk;}
    for(uint32_t k=0;k<active;++k){
      uint32_t idx=base+(i.hint+k)%active;auto* d=im->chunk_desc(idx);
      if(detail::chunk_state(d->state_owner.load(kSC))!=kChunkFree)continue;
      for(auto& pin:d->receipt)pin.store(0,kSC);
      d->payload_size.store(bytes,kSC);
      d->state_owner.store(detail::pack_chunk(kChunkLoaned,i.token),kSC);
      i.hint=(idx-base+1)%active;
      NMIPC_FAULT("b9_loaned");
      return idx;
    }
    if(active<cap){
      uint32_t add=batch<cap-active?batch:cap-active;
      NMIPC_FAULT("pub_before_commit");
#ifdef NMIPC_TEST_FAULTS
      if(std::getenv("NMIPC_FAIL_DATA_COMMIT")){i.last_error="injected data allocation failure";return kInvalidChunk;}
#endif
      if(!im->writable.commit_range(uint64_t(active)*stride,uint64_t(add)*stride,&i.last_error))return kInvalidChunk;
      NMIPC_FAULT("pub_after_commit");
      im->hdr->activated_chunks[i.slot].store(active+add,kSC);
      NMIPC_FAULT("pub_commit_advertised");
    } else reclaim_impl(im);
  }
  i.last_error="publisher capacity exhausted";return kInvalidChunk;
}
void* Publisher::payload_raw(uint32_t idx){
  auto& i=*impl_;auto* im=&i.channel;
  if(!i.open||idx>=im->options.num_chunks||idx/im->slot_capacity()!=i.slot)return nullptr;
  if(im->chunk_desc(idx)->state_owner.load(kSC)!=detail::pack_chunk(kChunkLoaned,i.token))return nullptr;
  return static_cast<uint8_t*>(im->writable.base())+uint64_t(idx%im->slot_capacity())*chunk_stride(im->options.chunk_size);
}
bool Publisher::publish(uint32_t idx,uint32_t bytes,uint32_t* out){
  if(out)*out=0;
  auto& i=*impl_;auto* im=&i.channel;
  if(!i.open){i.last_error="publisher not open";return false;}
  i.last_error.clear();
  if(idx>=im->options.num_chunks||idx/im->slot_capacity()!=i.slot||bytes>im->options.chunk_size){
    i.last_error="invalid chunk index or payload size";return false;
  }
  auto* d=im->chunk_desc(idx);
  if(d->state_owner.load(kSC)!=detail::pack_chunk(kChunkLoaned,i.token)){
    i.last_error="invalid or no longer owned loan";return false;
  }
  // Publish order is assigned before committing tickets. A reader snapshots
  // sequence before scanning, preventing later same-writer sends overtaking
  // earlier committed sends even if the writer fills a previously scanned cell.
  const uint64_t seq=im->hdr->publish_seq.fetch_add(1,kSC)+1;
  d->payload_size.store(bytes,kSC);d->publish_order.store(seq,kSC);
  d->state_owner.store(detail::pack_chunk(kChunkPublished,i.token),kSC);
  NMIPC_FAULT("b9_sealed");
  uint32_t count=0, active_readers=0;
  for(uint32_t s=0;s<kMaxSubscribers;++s)
    if(detail::slot_state(im->hdr->sub_slots[s].load(kSC))==kSlotActive)++active_readers;
  const uint32_t cap=im->options.publisher_chunk_limit;
  for(uint32_t s=0;s<kMaxSubscribers;++s){
    const uint64_t sv=im->hdr->sub_slots[s].load(kSC);
    if(detail::slot_state(sv)!=kSlotActive)continue;
    const uint32_t epoch=detail::slot_epoch(sv);
    auto* rm=im->ring_meta(s);
    const uint32_t depth=rm->depth_limit.load(kSC);
    if(!depth||depth>im->options.ring_capacity)continue;
    // Reserve one chunk against a single stalled reader when a peer exists.
    // Multiple disjoint held sets can still exhaust the bounded pool; fail
    // without waiting. A single-reader topic retains the B8 capacity rule.
    if(active_readers>1 && cap>1) {
      uint32_t pins=0, base=i.slot*im->slot_capacity();
      for(uint32_t k=0;k<cap;++k) {
        uint64_t r=im->chunk_desc(base+k)->receipt[s].load(kSC);
        if(r && receipt_epoch(r)==epoch)++pins;
      }
      if(pins>=cap-1){if(active_generation(im,s,epoch))rm->dropped.fetch_add(1,kSC);continue;}
    }
    const uint64_t ticket=ticket_value(epoch,idx);
    uint64_t q=receipt_value(epoch,B9Queued);
    d->receipt[s].store(q,kSC);
    NMIPC_FAULT("b9_pin_reserved");
    bool committed=false;
    auto* cells=im->ring_cells(s);
    for(uint32_t k=0;k<depth;++k){
      if(!active_generation(im,s,epoch))break;
      uint64_t x=cells[k].ticket.load(kSC);
      // Stale generation tickets can be discarded by CAS. A current
      // generation ticket is owned exclusively by its consumer.
      if(x && ticket_epoch(x)!=epoch){
        // Do not touch a new generation even if our initial snapshot was old.
        if(active_generation(im,s,epoch) && cells[k].ticket.compare_exchange_strong(x,0,kSC))x=0;
      }
      if(x)continue;
      NMIPC_FAULT("b9_before_ticket");
      if(cells[k].ticket.compare_exchange_strong(x,ticket,kSC)){
        committed=true;++count;NMIPC_FAULT("b9_after_ticket");break;
      }
    }
    if(!committed){
      d->receipt[s].compare_exchange_strong(q,0,kSC);
      if(active_generation(im,s,epoch))rm->dropped.fetch_add(1,kSC);
    }
  }
  sweep_publisher(im,i.slot,false);
  if(out)*out=count;
  return true;
}
void Publisher::cancel(uint32_t idx){
  auto& i=*impl_;auto* im=&i.channel;if(!i.open||idx>=im->options.num_chunks||idx/im->slot_capacity()!=i.slot)return;
  auto* d=im->chunk_desc(idx);uint64_t x=detail::pack_chunk(kChunkLoaned,i.token);
  d->state_owner.compare_exchange_strong(x,detail::pack_chunk(kChunkFree,kOwnerNone),kSC);
}
Channel::Stats Publisher::stats()const{return stats_impl(&impl_->channel);}
Channel::ReclaimReport Publisher::reclaim_dead_peers(){return reclaim_impl(&impl_->channel);}

struct SubscriberImpl{
  ChannelImpl channel;std::string last_error;uint32_t slot=kInvalidSlot,epoch=0,operations=0;
  os::SlotLock lock;bool open=false;
};
Subscriber::Subscriber():impl_(new SubscriberImpl()){}
Subscriber::~Subscriber(){close();delete impl_;}
bool Subscriber::open(const std::string& n,const ChannelOptions& o,uint32_t depth){
  close();auto& i=*impl_;auto* im=&i.channel;
  if(!open_channel(im,n,o)){i.last_error=im->last_error;return false;}
  if(!depth)depth=im->options.subscriber_queue_limit;
  if(depth>im->options.subscriber_queue_limit){i.last_error="subscriber depth exceeds topic queue limit";close_channel(im);return false;}
  if(!claim_endpoint(im,false,i.slot,i.epoch,i.lock,depth)){
    i.last_error=im->last_error;close_channel(im);return false;
  }
  i.open=true;i.last_error.clear();return true;
}
void Subscriber::close(){
  auto& i=*impl_;if(i.open){
    retire_subscriber(&i.channel,i.slot,i.epoch);
    unlease_slot(&i.channel,false,i.slot,i.lock);
    i.open=false;close_channel(&i.channel);
  }
  i.slot=kInvalidSlot;
}
bool Subscriber::is_open()const{return impl_->open;}
const std::string& Subscriber::last_error()const{return impl_->last_error;}
uint32_t Subscriber::slot()const{return is_open()?impl_->slot:kInvalidSlot;}
bool Subscriber::dequeue(uint32_t* out){
  auto& i=*impl_;auto* im=&i.channel;
  if(!i.open||!out){i.last_error="subscriber not open or invalid output argument";return false;}
  i.last_error.clear();
  // Do not wait for any writer/reclaimer. One bounded mailbox scan.
  auto* cells=im->ring_cells(i.slot);auto* rm=im->ring_meta(i.slot);
  const uint64_t watermark=im->hdr->publish_seq.load(kSC);
  uint32_t found=kInvalidChunk, cell=0;uint64_t best=UINT64_MAX,ticket=0;
  for(uint32_t k=0;k<rm->depth_limit.load(kSC);++k){
    uint64_t x=cells[k].ticket.load(kSC);if(!x)continue;
    if(ticket_epoch(x)!=i.epoch){cells[k].ticket.compare_exchange_strong(x,0,kSC);continue;}
    const uint32_t idx=ticket_chunk(x);if(idx>=im->options.num_chunks)continue;
    auto* d=im->chunk_desc(idx);
    const uint64_t seq=d->publish_order.load(kSC);
    if(seq<=watermark&&seq<best){best=seq;found=idx;cell=k;ticket=x;}
  }
  if(found==kInvalidChunk)return false;
  auto* d=im->chunk_desc(found);uint64_t q=receipt_value(i.epoch,B9Queued);
  if(!d->receipt[i.slot].compare_exchange_strong(q,receipt_value(i.epoch,B9Held),kSC)){
    cells[cell].ticket.compare_exchange_strong(ticket,0,kSC);return false;
  }
  NMIPC_FAULT("b9_held_before_dequeue");
  cells[cell].ticket.compare_exchange_strong(ticket,0,kSC);
  NMIPC_FAULT("b9_held_after_dequeue");
  if(!im->map_reader(found/im->slot_capacity())){
    i.last_error=im->last_error;release(found);rm->dropped.fetch_add(1,kSC);return false;
  }
  rm->received.fetch_add(1,kSC);*out=found;return true;
}
const void* Subscriber::payload_raw(uint32_t idx)const{
  auto& i=*impl_;auto* im=&i.channel;
  if(!i.open||idx>=im->options.num_chunks||
     im->chunk_desc(idx)->receipt[i.slot].load(kSC)!=receipt_value(i.epoch,B9Held))return nullptr;
  return im->chunk_data(idx);
}
uint32_t Subscriber::payload_size(uint32_t idx)const{
  auto& i=*impl_;auto* im=&i.channel;
  if(!i.open||idx>=im->options.num_chunks)return 0;
  if(im->chunk_desc(idx)->receipt[i.slot].load(kSC)!=receipt_value(i.epoch,B9Held))return 0;
  return im->chunk_desc(idx)->payload_size.load(kSC);
}
void Subscriber::release(uint32_t idx){
  auto& i=*impl_;auto* im=&i.channel;
  if(!i.open||idx>=im->options.num_chunks)return;
  uint64_t h=receipt_value(i.epoch,B9Held);
  im->chunk_desc(idx)->receipt[i.slot].compare_exchange_strong(h,0,kSC);
  NMIPC_FAULT("b9_returned");
}
uint64_t Subscriber::received_count()const{return is_open()?impl_->channel.ring_meta(impl_->slot)->received.load(kSC):0;}
uint64_t Subscriber::dropped_count()const{return is_open()?impl_->channel.ring_meta(impl_->slot)->dropped.load(kSC):0;}
Channel::Stats Subscriber::stats()const{return stats_impl(&impl_->channel);}
Channel::ReclaimReport Subscriber::reclaim_dead_peers(){return reclaim_impl(&impl_->channel);}
