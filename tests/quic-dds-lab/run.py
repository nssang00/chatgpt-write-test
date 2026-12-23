"""Run on a disposable Linux CI runner as root; namespace-only network changes."""
import csv, json, pathlib, subprocess as sp, sys, time, statistics, math, os
mode=sys.argv[1]
root=pathlib.Path("results"); root.mkdir(exist_ok=True)
names=["lab-a","lab-b","lab-wan"]
pids=[]
def c(*a): return sp.run(a,check=True,text=True,capture_output=True).stdout
def ip(ns,*a): return c("ip","-n",ns,*a)
def tc(dev,delay,jitter,loss,rate):
    c("ip","netns","exec","lab-wan","tc","qdisc","replace","dev",dev,"root","netem","limit","1000","delay",f"{delay}ms",f"{jitter}ms","loss",f"{loss}%","rate",f"{rate}mbit")
def profile(delay_ab,delay_ba,jitter,loss,down=False):
    if down:
        for dev in ("lab-pa","lab-pb"):
            c("ip","netns","exec","lab-wan","tc","qdisc","replace","dev",dev,"root","netem","loss","100%")
    else:
        tc("lab-pb",delay_ab,jitter,loss,20)
        tc("lab-pa",delay_ba,jitter,loss,100)
def launch(ns,role):
    fd=open(root/f"{role}.log","w")
    x=sp.Popen(["ip","netns","exec",ns,sys.executable,"-u","tests/quic-dds-lab/bench.py",role,mode,str(start),str(end),str(root/f"{role}.csv")],stdout=fd,stderr=sp.STDOUT)
    pids.append((role,x,fd))
def sleep_until(t): time.sleep(max(0,t-time.monotonic()))
def percentile(a,q):
    return sorted(a)[max(0,math.ceil(len(a)*q)-1)] if a else None
try:
    for n in names:
        c("ip","netns","add",n); ip(n,"link","set","lo","up")
    c("ip","link","add","lab-va","type","veth","peer","name","lab-pa")
    c("ip","link","add","lab-vb","type","veth","peer","name","lab-pb")
    for dev,ns in [("lab-va","lab-a"),("lab-vb","lab-b"),("lab-pa","lab-wan"),("lab-pb","lab-wan")]:
        c("ip","link","set",dev,"netns",ns)
    ip("lab-wan","link","add","br0","type","bridge","stp_state","0")
    for dev in ["lab-pa","lab-pb"]:
        ip("lab-wan","link","set",dev,"master","br0");ip("lab-wan","link","set",dev,"up")
    ip("lab-wan","link","set","br0","up")
    for ns,dev,addr in [("lab-a","lab-va","192.0.2.1/24"),("lab-b","lab-vb","192.0.2.2/24")]:
        ip(ns,"addr","add",addr,"dev",dev);ip(ns,"link","set",dev,"up")
    print(c("ip","netns","exec","lab-a","ping","-c","2","-W","2","192.0.2.2"),flush=True)
    # Sample scenario: 50/100ms RTT modes; 180ms degraded asymmetric mode.
    # Bandwidth 100 Mbps down / 20 Mbps up. Loss and outage cadence are assumptions.
    phases=[(0,25,25,5,0.2,False),(10,50,50,10,1,False),
        (20,0,0,0,100,True),(21,50,50,10,1,False),
        (30,0,0,0,100,True),(35,120,60,20,3,False),
        (45,0,0,0,100,True),(65,25,25,5,0.2,False)]
    (root/"profile.json").write_text(json.dumps({"phases":phases,"columns":["offset_s","a_to_b_delay_ms","b_to_a_delay_ms","jitter_ms","loss_percent","blackout"],"rate_ab_mbps":20,"rate_ba_mbps":100,"duration_s":80,"message_hz":20,"payload_bytes":512},indent=2))
    profile(*phases[0][1:])
    start=time.monotonic()+12;end=start+80
    if not mode.startswith("direct"):
        launch("lab-b","rx");time.sleep(1.5);launch("lab-a","tx")
    launch("lab-b","sub");launch("lab-a","pub")
    with open(root/"events.csv","w",newline="",buffering=1) as f:
        w=csv.writer(f);w.writerow(["offset","actual_mono","blackout","qdisc"])
        for off,ab,ba,jit,loss,down in phases:
            sleep_until(start+off)
            for role,x,fd in pids:
                if x.poll() is not None: raise RuntimeError(f"{role} stopped before scenario; exit {x.returncode}")
            profile(ab,ba,jit,loss,down)
            timestamp=time.monotonic()
            w.writerow([off,timestamp,down,c("ip","netns","exec","lab-wan","tc","-s","qdisc","show")])
            print(f"phase {off}s, blackout={down}",flush=True)
    sleep_until(end+15)
    for role,x,fd in pids:
        rc=x.wait(timeout=10);fd.close()
        if rc: raise RuntimeError(f"{role} failed with {rc}")
    tx=list(csv.DictReader(open(root/"pub.csv")));rx=list(csv.DictReader(open(root/"sub.csv")))
    sent={int(x["seq"]):float(x["sent"]) for x in tx if x["status"]=="ok"}
    received={}
    for x in rx:
        i=int(x["seq"])
        if i in sent: received.setdefault(i,float(x["recorded"]))
    lats=[1000*(t-sent[i]) for i,t in received.items()]
    before=sum(t<start+10 for t in received.values())
    after=sum(t>=start+65 for t in received.values())
    summary={"mode":mode,"attempted":len(tx),"accepted_by_writer":len(sent),"unique_received":len(received),"delivery_pct":100*len(received)/len(tx) if tx else None,"latency_median_ms":statistics.median(lats) if lats else None,"latency_p95_ms":percentile(lats,.95),"latency_p99_ms":percentile(lats,.99),"received_first_10s":before,"received_after_65s":after}
    (root/"summary.json").write_text(json.dumps(summary,indent=2))
    print(json.dumps(summary,indent=2),flush=True)
    if not before or not after: raise RuntimeError("Missing baseline or post-blackout delivery; not a valid complete trial")
finally:
    for role,x,fd in pids:
        if x.poll() is None:
            x.terminate()
            try:x.wait(timeout=3)
            except sp.TimeoutExpired:x.kill()
        if not fd.closed: fd.close()
    for n in names: sp.run(["ip","netns","del",n],stdout=sp.DEVNULL,stderr=sp.DEVNULL)
