"""Synthetic message benchmark; no real endpoint or application data."""
import argparse, asyncio, csv, os, socket, ssl, struct, time
from dataclasses import dataclass
from cyclonedds.domain import Domain, DomainParticipant
from cyclonedds.topic import Topic
from cyclonedds.pub import DataWriter
from cyclonedds.sub import DataReader
from cyclonedds.idl import IdlStruct
from cyclonedds.idl.types import uint32, float64
from cyclonedds.qos import Qos, Policy
from cyclonedds.util import duration
from aioquic.asyncio import connect, serve, QuicConnectionProtocol
from aioquic.quic.configuration import QuicConfiguration
from aioquic.quic.events import StreamDataReceived, DatagramFrameReceived

@dataclass
class LabSample(IdlStruct, typename="LabSample"):
    seq: uint32
    sent: float64
    payload: str

P = argparse.ArgumentParser()
P.add_argument("role", choices=["pub","sub","tx","rx"])
P.add_argument("mode")
P.add_argument("start", type=float)
P.add_argument("end", type=float)
P.add_argument("output")
p = P.parse_args()
A="192.0.2.1"; B="192.0.2.2"; PORT=19000
SIZE=524
FMT="!Id512s"
domains=[]
def entity(domain_id, side, wan, role, reliable=True):
    ip = (A if side=="a" else B) if wan else "127.0.0.1"
    peer = (B if side=="a" else A) if wan else ip
    xml=f'<CycloneDDS><Domain id="{domain_id}"><General><Interfaces><NetworkInterface address="{ip}"/></Interfaces><AllowMulticast>false</AllowMulticast></General><Discovery><ParticipantIndex>auto</ParticipantIndex><Peers><Peer address="{peer}"/></Peers></Discovery></Domain></CycloneDDS>'
    d=Domain(domain_id,xml); domains.append(d)
    dp=DomainParticipant(domain_id)
    topic=Topic(dp,"LabData",LabSample)
    qos=Qos(Policy.Reliability.Reliable(max_blocking_time=duration(milliseconds=100)) if reliable else Policy.Reliability.BestEffort, Policy.History.KeepLast(512))
    ep=DataWriter(dp,topic,qos=qos) if role=="w" else DataReader(dp,topic,qos=qos)
    domains.extend([dp,topic,ep])
    return ep
def pack(s): return struct.pack(FMT,s.seq,s.sent,s.payload.encode())
def unpack(b):
    i,t,x=struct.unpack(FMT,b)
    return LabSample(i,t,x.decode())
def samples(r):
    for x in r.take(100):
        if isinstance(x,LabSample): yield x
def wait_until(t):
    while time.monotonic()<t: time.sleep(min(.02,max(0,t-time.monotonic())))
direct=p.mode.startswith("direct")
rel=p.mode.startswith("relay")
reliable=not p.mode.endswith("-be")
local_id=10 if p.role in ["pub","tx"] else 20
side="a" if p.role in ["pub","tx"] else "b"
def local(role): return entity(local_id,side,False,role)
def wan(role): return entity(30,side,True,role,reliable)
def run_app():
    role="w" if p.role=="pub" else "r"
    ep=wan(role) if direct else local(role)
    with open(p.output,"w",newline="",buffering=1) as f:
        w=csv.writer(f); w.writerow(["seq","sent","recorded","status"])
        if role=="w":
            wait_until(p.start)
            i=0
            while p.start+i*.05<p.end:
                wait_until(p.start+i*.05)
                t=time.monotonic()
                try:
                    ep.write(LabSample(i,t,"x"*512)); status="ok"
                except Exception as e: status=type(e).__name__
                w.writerow([i,t,time.monotonic(),status]); i+=1
        else:
            while time.monotonic()<p.end+12:
                for s in samples(ep): w.writerow([s.seq,s.sent,time.monotonic(),"ok"])
                time.sleep(.002)

def relay_dds():
    r,w=(local("r"),wan("w")) if p.role=="tx" else (wan("r"),local("w"))
    while time.monotonic()<p.end+12:
        for s in samples(r):
            try: w.write(s)
            except Exception as e: print("relay write error",e,flush=True)
        time.sleep(.002)

def socket_gateway():
    tcp=p.mode=="tcp"
    if p.role=="tx":
        r=local("r")
        s=socket.socket(socket.AF_INET,socket.SOCK_STREAM if tcp else socket.SOCK_DGRAM)
        if tcp:
            s.settimeout(3); s.connect((B,PORT)); s.settimeout(30)
            s.setsockopt(socket.IPPROTO_TCP,socket.TCP_NODELAY,1)
        while time.monotonic()<p.end+12:
            for m in samples(r):
                if tcp: s.sendall(pack(m))
                else: s.sendto(pack(m),(B,PORT))
            time.sleep(.002)
        s.close()
    else:
        w=local("w")
        s=socket.socket(socket.AF_INET,socket.SOCK_STREAM if tcp else socket.SOCK_DGRAM)
        s.setsockopt(socket.SOL_SOCKET,socket.SO_REUSEADDR,1)
        s.bind((B,PORT))
        if tcp:
            s.listen(); s.settimeout(15); c,_=s.accept()
        else: c=s
        c.settimeout(.2); buf=b""
        while time.monotonic()<p.end+12:
            try: b=c.recv(65536)
            except socket.timeout: continue
            if not b: break
            if tcp:
                buf+=b
                while len(buf)>=SIZE:
                    w.write(unpack(buf[:SIZE])); buf=buf[SIZE:]
            elif len(b)==SIZE: w.write(unpack(b))
        c.close(); s.close()

async def quic_gateway():
    config=QuicConfiguration(is_client=p.role=="tx",alpn_protocols=["lab"],max_datagram_frame_size=65536,idle_timeout=90)
    if p.role=="rx":
        writer=local("w")
        config.load_cert_chain("cert.pem","key.pem")
        class Receiver(QuicConnectionProtocol):
            def __init__(self,*a,**kw):
                super().__init__(*a,**kw); self.buffers={}
            def quic_event_received(self,event):
                if isinstance(event,DatagramFrameReceived) and len(event.data)==SIZE:
                    writer.write(unpack(event.data))
                elif isinstance(event,StreamDataReceived):
                    b=self.buffers.get(event.stream_id,b"")+event.data
                    while len(b)>=SIZE:
                        writer.write(unpack(b[:SIZE])); b=b[SIZE:]
                    self.buffers[event.stream_id]=b
        server=await serve(B,PORT,configuration=config,create_protocol=Receiver)
        while time.monotonic()<p.end+12: await asyncio.sleep(.1)
        server.close()
    else:
        config.server_name="localhost"
        config.load_verify_locations("cert.pem")
        r=local("r")
        async with connect(B,PORT,configuration=config) as q:
            sid=q._quic.get_next_available_stream_id()
            while time.monotonic()<p.end+10:
                for m in samples(r):
                    if p.mode=="quic-dgram": q._quic.send_datagram_frame(pack(m))
                    else: q._quic.send_stream_data(sid,pack(m),end_stream=False)
                    q.transmit()
                await asyncio.sleep(.002)
def msquic_gateway():
    import subprocess, select
    cmd=[os.environ["DOTNET_BIN"],os.path.abspath("bridge-out/Bridge.dll"),p.role]
    if p.role=="tx":
        r=local("r")
        child=subprocess.Popen(cmd,stdin=subprocess.PIPE)
        try:
            while time.monotonic()<p.end+10:
                if child.poll() is not None: raise RuntimeError("MsQuic sender terminated")
                for m in samples(r):
                    child.stdin.write(pack(m)); child.stdin.flush()
                time.sleep(.002)
            child.stdin.close()
            if child.wait(timeout=5)!=0: raise RuntimeError("MsQuic sender failed")
        finally:
            if child.poll() is None: child.kill(); child.wait()
    else:
        w=local("w")
        child=subprocess.Popen(cmd,stdout=subprocess.PIPE)
        buf=b""
        try:
            while time.monotonic()<p.end+12:
                ready,_,_=select.select([child.stdout],[],[],.05)
                if not ready: continue
                b=os.read(child.stdout.fileno(),65536)
                if not b:
                    if child.wait(timeout=2)!=0: raise RuntimeError("MsQuic receiver failed")
                    break
                buf+=b
                while len(buf)>=SIZE:
                    w.write(unpack(buf[:SIZE])); buf=buf[SIZE:]
            if buf: raise RuntimeError("Incomplete message framing")
        finally:
            if child.poll() is None: child.terminate(); child.wait(timeout=3)

if p.role in ["pub","sub"]: run_app()
elif rel: relay_dds()
elif p.mode in ["tcp","udp"]: socket_gateway()
elif p.mode=="msquic-stream": msquic_gateway()
else: asyncio.run(quic_gateway())
