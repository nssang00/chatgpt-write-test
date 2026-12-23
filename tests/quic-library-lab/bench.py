"""Generic bulk QUIC stream benchmark (synthetic data only)."""
import asyncio,sys,time,json,resource
from aioquic.asyncio import serve,connect
from aioquic.quic.configuration import QuicConfiguration
N=4*1024*1024
ALPN=["quic-lab"]
def cpu():
    r=resource.getrusage(resource.RUSAGE_SELF)
    return r.ru_utime+r.ru_stime
async def run():
    server=sys.argv[1]=="server"
    cfg=QuicConfiguration(is_client=not server,alpn_protocols=ALPN,max_data=16*1024*1024,max_stream_data=16*1024*1024,idle_timeout=60)
    if server:
        cfg.load_cert_chain("cert.pem","key.pem")
        finished=asyncio.Event()
        async def handle(reader,writer):
            count=0
            while b:=await reader.read(65536):
                count+=len(b)
            assert count==N,count
            writer.write(b"\x01");writer.write_eof();await writer.drain()
            print(json.dumps({"bytes_received":count,"cpu_s":cpu()}),flush=True)
            finished.set()
        srv=await serve("192.0.2.2",19000,configuration=cfg,stream_handler=lambda r,w:asyncio.create_task(handle(r,w)))
        print("READY",flush=True)
        await asyncio.wait_for(finished.wait(),120)
        await asyncio.sleep(2);srv.close()
    else:
        cfg.server_name="localhost";cfg.load_verify_locations("cert.pem")
        handshake=time.monotonic()
        async with connect("192.0.2.2",19000,configuration=cfg) as q:
            hs=(time.monotonic()-handshake)*1000
            reader,writer=await q.create_stream()
            t=time.monotonic();c=cpu()
            for _ in range(N//65536):
                writer.write(b"Z"*65536);await writer.drain()
            writer.write_eof()
            assert await asyncio.wait_for(reader.readexactly(1),120)==b"\x01"
            dt=time.monotonic()-t
            print(json.dumps({"bytes":N,"seconds":dt,"goodput_mbps":N*8/dt/1e6,"handshake_ms":hs,"client_cpu_s":cpu()-c}),flush=True)
asyncio.run(run())
