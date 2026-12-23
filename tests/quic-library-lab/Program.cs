using System;
using System.Diagnostics;
using System.Net;
using System.Net.Quic;
using System.Net.Security;
using System.Security.Cryptography.X509Certificates;
using System.Text.Json;
using System.Threading;
using System.Threading.Tasks;

const int N = 4*1024*1024;
var alpn = new SslApplicationProtocol("quic-lab");
using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(150));
var ct = timeout.Token;
using var proc = Process.GetCurrentProcess();
double Cpu() => proc.TotalProcessorTime.TotalSeconds;
if (!QuicConnection.IsSupported) throw new Exception("System.Net.Quic unsupported; verify libmsquic");
if (args[0]=="server")
{
    using var cert = X509Certificate2.CreateFromPemFile("cert.pem","key.pem");
    await using var listener=await QuicListener.ListenAsync(new QuicListenerOptions {
        ListenEndPoint=new IPEndPoint(IPAddress.Parse("192.0.2.2"),19000),
        ApplicationProtocols=new(){alpn},
        ConnectionOptionsCallback=(_,_,_)=>ValueTask.FromResult(new QuicServerConnectionOptions {
            DefaultCloseErrorCode=0,DefaultStreamErrorCode=1,IdleTimeout=TimeSpan.FromSeconds(60),
            ServerAuthenticationOptions=new SslServerAuthenticationOptions {
                ServerCertificate=cert,ApplicationProtocols=new(){alpn}
            }
        })
    },ct);
    Console.WriteLine("READY");
    await using var conn=await listener.AcceptConnectionAsync(ct);
    await using var stream=await conn.AcceptInboundStreamAsync(ct);
    var buf=new byte[65536]; int count=0,r;
    while ((r=await stream.ReadAsync(buf,ct))>0) count+=r;
    if(count!=N) throw new Exception($"Received {count} bytes");
    await stream.WriteAsync(new byte[]{1},ct);stream.CompleteWrites();
    Console.WriteLine(JsonSerializer.Serialize(new {bytes_received=count,cpu_s=Cpu()}));
    await Task.Delay(2000,ct);
}
else
{
    using var cert=X509Certificate2.CreateFromPemFile("cert.pem","key.pem");
    var hs=Stopwatch.StartNew();
    await using var conn=await QuicConnection.ConnectAsync(new QuicClientConnectionOptions {
        RemoteEndPoint=new IPEndPoint(IPAddress.Parse("192.0.2.2"),19000),
        DefaultCloseErrorCode=0,DefaultStreamErrorCode=1,IdleTimeout=TimeSpan.FromSeconds(60),
        ClientAuthenticationOptions=new SslClientAuthenticationOptions {
            TargetHost="localhost",ApplicationProtocols=new(){alpn},
            RemoteCertificateValidationCallback=(_,remote,_,_)=>remote!=null && remote.GetCertHashString()==cert.GetCertHashString()
        }
    },ct);
    var handshake_ms=hs.Elapsed.TotalMilliseconds;
    await using var stream=await conn.OpenOutboundStreamAsync(QuicStreamType.Bidirectional,ct);
    var b=new byte[65536];Array.Fill(b,(byte)90);
    var watch=Stopwatch.StartNew();var cpu=Cpu();
    for(int i=0;i<N/b.Length;i++)await stream.WriteAsync(b,ct);
    stream.CompleteWrites();
    var ack=new byte[1];
    if(await stream.ReadAsync(ack,ct)!=1 || ack[0]!=1)throw new Exception("missing ack");
    var seconds=watch.Elapsed.TotalSeconds;
    Console.WriteLine(JsonSerializer.Serialize(new {bytes=N,seconds,goodput_mbps=N*8/seconds/1e6,handshake_ms,client_cpu_s=Cpu()-cpu}));
    // Wait for the server to finish its stream.
    await stream.ReadAsync(ack,ct);
}
