"""Synthetic OneWeb-inspired WAN screening, not measured RF trace replay."""
import asyncio, json, os, pathlib, socket, statistics, struct, subprocess, sys, time
from importlib.metadata import version

ROOT = pathlib.Path("oneweb-results").resolve()
IP = "10.231.0.2"
PORT = 7447
SIZE = 512
HZ = 50
# duration seconds, one-way delay ms, jitter ms, loss, uplink/downlink rate
PROFILE = [
    ("baseline", 5, 1, 0, "0%", "100mbit", "100mbit"),
    ("normal", 12, 40, 5, "0.1%", "20mbit", "100mbit"),
    ("portal_change", 12, 80, 15, "1%", "5mbit", "30mbit"),
    ("burst", 12, 80, 20, "gemodel 1% 20% 90% 0.1%", "5mbit", "30mbit"),
    ("outage_short", 2, 40, 0, "100%", "20mbit", "100mbit"),
    ("recovery_short", 8, 40, 5, "0.1%", "20mbit", "100mbit"),
    ("outage_long", 15, 40, 0, "100%", "20mbit", "100mbit"),
    ("recovery_long", 15, 40, 5, "0.1%", "20mbit", "100mbit"),
]
DURATION = sum(p[1] for p in PROFILE)
def run(*args):
    subprocess.run(args, check=True)
def record(f, data):
    f.write(json.dumps(data)+"\n")
    f.flush()
def mark(name):
    (ROOT/name).touch()
def packet(i):
    return struct.pack("!QQ", i, time.monotonic_ns()) + bytes(SIZE-16)
def zen_config(proto, receiver):
    import zenoh
    transport = proto.split("-")[1]
    c = zenoh.Config()
    def put(k,v): c.insert_json5(k,json.dumps(v))
    put("mode","peer")
    put("scouting/multicast/enabled",False)
    put("scouting/gossip/enabled",False)
    put("listen/endpoints",[transport+"/"+IP+":"+str(PORT)] if receiver else [])
    put("connect/endpoints",[] if receiver else [transport+"/"+IP+":"+str(PORT)])
    if transport=="quic":
        put("transport/link/tls/root_ca_certificate",str(ROOT/"ca.pem"))
        put("transport/link/tls/listen_certificate",str(ROOT/"cert.pem"))
        put("transport/link/tls/listen_private_key",str(ROOT/"key.pem"))
    return c

def qconfig(client):
    from aioquic.quic.configuration import QuicConfiguration
    c=QuicConfiguration(is_client=client,alpn_protocols=["oneweb-bench"],idle_timeout=60)
    if client:
        c.load_verify_locations(str(ROOT/"ca.pem"))
        c.server_name=IP
    else:
        c.load_cert_chain(str(ROOT/"cert.pem"),str(ROOT/"key.pem"))
    return c

async def receiver(proto):
    with (ROOT/"received.jsonl").open("w",buffering=1) as f:
        def accept(data):
            if len(data)!=SIZE: return
            seq, sent=struct.unpack("!QQ",data[:16])
            record(f,[seq,sent,time.monotonic_ns()])
        async def stream(reader,writer):
            try:
                while True: accept(await reader.readexactly(SIZE))
            except (asyncio.IncompleteReadError,ConnectionError):
                pass
        def handler(r,w): asyncio.create_task(stream(r,w))
        if proto=="tcp":
            server=await asyncio.start_server(handler,IP,PORT)
        elif proto=="udp":
            class Datagram(asyncio.DatagramProtocol):
                def datagram_received(self,data,addr): accept(data)
            server,_=await asyncio.get_running_loop().create_datagram_endpoint(Datagram,local_addr=(IP,PORT))
        elif proto=="quic":
            from aioquic.asyncio import serve
            server=await serve(IP,PORT,configuration=qconfig(False),stream_handler=handler)
        else:
            import zenoh
            session=zenoh.open(zen_config(proto,True))
            sub=session.declare_subscriber("bench/data",lambda s: accept(s.payload.to_bytes()))
        mark("receiver.ready")
        await asyncio.sleep(DURATION+60)

async def emit(send):
    mark("sender.ready")
    while not (ROOT/"start").exists(): await asyncio.sleep(.01)
    start=float((ROOT/"start").read_text())
    with (ROOT/"sent.jsonl").open("w",buffering=1) as f:
        for i in range(DURATION*HZ):
            target=start+i/HZ
            await asyncio.sleep(max(0,target-time.monotonic()))
            # Preserve fixed offered load; do not burst stale scheduled messages.
            if time.monotonic()-target > .1:
                record(f,[i,"schedule_missed"])
                continue
            try:
                await send(packet(i))
                record(f,[i,"accepted"])
            except Exception as exc:
                record(f,[i,"error:"+type(exc).__name__])
        await asyncio.sleep(8)

async def sender(proto):
    if proto=="udp":
        sock=socket.socket(socket.AF_INET,socket.SOCK_DGRAM)
        async def send(data): sock.sendto(data,(IP,PORT))
        await emit(send)
    elif proto=="tcp":
        r,w=await asyncio.open_connection(IP,PORT)
        w.get_extra_info("socket").setsockopt(socket.IPPROTO_TCP,socket.TCP_NODELAY,1)
        async def send(data):
            w.write(data)
            await w.drain()
        await emit(send)
        w.close()
    elif proto=="quic":
        from aioquic.asyncio import connect
        async with connect(IP,PORT,configuration=qconfig(True)) as conn:
            r,w=await conn.create_stream()
            async def send(data):
                w.write(data)
                await w.drain()
            await emit(send)
    else:
        import zenoh
        with zenoh.open(zen_config(proto,False)) as session:
            pub=session.declare_publisher("bench/data",congestion_control=zenoh.CongestionControl.DROP,express=True)
            await asyncio.sleep(2)
            async def send(data): pub.put(data)
            await emit(send)

def certificates():
    def openssl(*args): run("openssl",*args)
    openssl("req","-x509","-newkey","rsa:2048","-nodes","-days","2","-subj","/CN=Benchmark CA","-keyout",str(ROOT/"ca.key"),"-out",str(ROOT/"ca.pem"))
    openssl("req","-newkey","rsa:2048","-nodes","-subj","/CN="+IP,"-keyout",str(ROOT/"key.pem"),"-out",str(ROOT/"csr.pem"))
    (ROOT/"ext").write_text("subjectAltName=IP:"+IP+"\nbasicConstraints=CA:FALSE\nextendedKeyUsage=serverAuth,clientAuth\n")
    openssl("x509","-req","-in",str(ROOT/"csr.pem"),"-CA",str(ROOT/"ca.pem"),"-CAkey",str(ROOT/"ca.key"),"-CAcreateserial","-days","2","-extfile",str(ROOT/"ext"),"-out",str(ROOT/"cert.pem"))
def netem(p, change):
    _,_,delay,jitter,loss,up,down=p
    for ns,dev,rate in [("owa","va",up),("owb","vb",down)]:
        cmd=["ip","netns","exec",ns,"tc","qdisc",change,"dev",dev,"root","netem","limit","10000","delay",str(delay)+"ms"]
        if jitter: cmd.append(str(jitter)+"ms")
        cmd+=["loss"]+loss.split()+["rate",rate]
        run(*cmd)
def wait_ready(name,proc):
    for _ in range(300):
        if proc.poll() is not None: raise RuntimeError(name+" process exited")
        if (ROOT/name).exists(): return
        time.sleep(.1)
    raise TimeoutError(name)
def summarize(proto,start):
    rows=[json.loads(s) for s in (ROOT/"received.jsonl").read_text().splitlines()]
    sent=[json.loads(s) for s in (ROOT/"sent.jsonl").read_text().splitlines()]
    first={}
    for i,t,r in rows: first.setdefault(i,(t,r))
    def metrics(a,b):
        sample=[(r-t)/1e6 for i,(t,r) in first.items() if a<=i<b]
        sample.sort()
        def percentile(p): return round(sample[min(len(sample)-1,int((len(sample)-1)*p))],3) if sample else None
        return {"offered":b-a,"received":len(sample),"delivery_pct":round(100*len(sample)/(b-a),3),"within_250ms_pct":round(100*sum(x<=250 for x in sample)/(b-a),3),"p50_ms":percentile(.5),"p95_ms":percentile(.95),"p99_ms":percentile(.99),"max_ms":max(sample,default=None)}
    out={"protocol":proto,"versions":{k:version(k) for k in ["aioquic","eclipse-zenoh"]},"overall":metrics(0,DURATION*HZ),"duplicates":len(rows)-len(first),"sender_status":{status:sum(v==status for _,v in sent) for status in set(v for _,v in sent)},"phases":{}}
    offset=0
    for name,dur,*_ in PROFILE:
        out["phases"][name]=metrics(offset*HZ,(offset+dur)*HZ)
        if name.startswith("recovery"):
            end=start+offset
            fresh=[r/1e9-end for t,r in first.values() if t/1e9>=end and r/1e9>=end and (r-t)/1e6<=250]
            out["phases"][name]["fresh_recovery_s"]=min(fresh,default=None)
        offset+=dur
    print(json.dumps(out,indent=2),flush=True)
    (ROOT/"summary.json").write_text(json.dumps(out,indent=2))
    if out["phases"]["baseline"]["delivery_pct"]<90: raise RuntimeError("Invalid baseline; inspect setup")
def orchestrate(proto):
    ROOT.mkdir(exist_ok=True)
    certificates()
    processes=[]
    try:
        run("ip","netns","add","owa")
        run("ip","netns","add","owb")
        run("ip","link","add","va","type","veth","peer","name","vb")
        for ns,dev,addr in [("owa","va","10.231.0.1/24"),("owb","vb",IP+"/24")]:
            run("ip","link","set",dev,"netns",ns)
            run("ip","-n",ns,"addr","add",addr,"dev",dev)
            run("ip","-n",ns,"link","set",dev,"up")
            run("ip","-n",ns,"link","set","lo","up")
        netem(PROFILE[0],"add")
        for ns,role in [("owb","receiver"),("owa","sender")]:
            p=subprocess.Popen(["ip","netns","exec",ns,sys.executable,__file__,proto,role])
            processes.append(p)
            wait_ready(role+".ready",p)
        start=time.monotonic()+1
        (ROOT/"start").write_text(str(start))
        offset=0
        for phase in PROFILE:
            time.sleep(max(0,start+offset-time.monotonic()))
            netem(phase,"change")
            offset+=phase[1]
        processes[1].wait(timeout=DURATION+30)
        if processes[1].returncode: raise RuntimeError("sender failed")
        summarize(proto,start)
    finally:
        for p in processes:
            if p.poll() is None: p.terminate()
        for p in processes:
            try: p.wait(timeout=5)
            except subprocess.TimeoutExpired: p.kill(); p.wait()
        for ns in ["owa","owb"]: subprocess.run(["ip","netns","del",ns],check=False)
        for name in ["ca.key","key.pem","csr.pem","ca.srl"]:
            (ROOT/name).unlink(missing_ok=True)

if __name__=="__main__":
    proto=sys.argv[1]
    if len(sys.argv)==2: orchestrate(proto)
    elif sys.argv[2]=="receiver": asyncio.run(receiver(proto))
    else: asyncio.run(sender(proto))
