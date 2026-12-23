using System;
using System.Net;
using System.Net.Quic;
using System.Net.Security;
using System.Security.Cryptography.X509Certificates;
using System.Threading;
using System.Threading.Tasks;

var alpn=new SslApplicationProtocol("lab");
using var ctSource=new CancellationTokenSource(TimeSpan.FromSeconds(150));
var ct=ctSource.Token;
if(!QuicConnection.IsSupported)throw new Exception("libmsquic unavailable");
using var cert=X509Certificate2.CreateFromPemFile("cert.pem","key.pem");
if(args[0]=="rx")
{
    await using var listener=await QuicListener.ListenAsync(new QuicListenerOptions {
        ListenEndPoint=new IPEndPoint(IPAddress.Parse("192.0.2.2"),19000),
        ApplicationProtocols=new(){alpn},
        ConnectionOptionsCallback=(_,_,_)=>ValueTask.FromResult(new QuicServerConnectionOptions {
            DefaultCloseErrorCode=0,DefaultStreamErrorCode=1,IdleTimeout=TimeSpan.FromSeconds(90),
            ServerAuthenticationOptions=new SslServerAuthenticationOptions {
                ServerCertificate=cert,ApplicationProtocols=new(){alpn}
            }
        })
    },ct);
    Console.Error.WriteLine("MsQuic RX ready");
    await using var conn=await listener.AcceptConnectionAsync(ct);
    await using var stream=await conn.AcceptInboundStreamAsync(ct);
    var output=Console.OpenStandardOutput();
    byte[] buf=new byte[65536];int n;
    while((n=await stream.ReadAsync(buf,ct))>0)
    {
        await output.WriteAsync(buf.AsMemory(0,n),ct);
        await output.FlushAsync(ct);
    }
    stream.CompleteWrites();
    // Wait for FIN to be acknowledged before disposing.
    await stream.WritesClosed.WaitAsync(ct);
}
else
{
    await using var conn=await QuicConnection.ConnectAsync(new QuicClientConnectionOptions {
        RemoteEndPoint=new IPEndPoint(IPAddress.Parse("192.0.2.2"),19000),
        DefaultCloseErrorCode=0,DefaultStreamErrorCode=1,IdleTimeout=TimeSpan.FromSeconds(90),
        ClientAuthenticationOptions=new SslClientAuthenticationOptions {
            TargetHost="localhost",ApplicationProtocols=new(){alpn},
            RemoteCertificateValidationCallback=(_,remote,_,_)=>remote!=null && remote.GetCertHashString()==cert.GetCertHashString()
        }
    },ct);
    Console.Error.WriteLine("MsQuic TX connected");
    await using var stream=await conn.OpenOutboundStreamAsync(QuicStreamType.Bidirectional,ct);
    var input=Console.OpenStandardInput();
    byte[] buf=new byte[65536];int n;
    while((n=await input.ReadAsync(buf,ct))>0)
        await stream.WriteAsync(buf.AsMemory(0,n),ct);
    stream.CompleteWrites();
    // Peer sends no payload, only FIN.
    while(await stream.ReadAsync(buf,ct)>0){}
}
