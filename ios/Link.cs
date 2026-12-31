using System;
using System.Buffers.Binary;
using System.IO;
using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Threading;
using System.Threading.Tasks;

namespace Shizhen.Phone;

// A session is kept in memory only. Neither the QR nor the random peer ID is logged.
internal sealed class Pair
{
    internal readonly IPAddress Address;
    internal readonly ushort Port;
    internal readonly byte[] Pin;
    internal readonly string Token;
    internal readonly bool Restore;
    internal readonly string Peer = Base64Url(RandomNumberGenerator.GetBytes(32));

    static string Base64Url(byte[] b) => Convert.ToBase64String(b).TrimEnd('=').Replace('+','-').Replace('/','_');
    static byte[] Decode(string value)
    {
        if (value.Length != 43) throw new FormatException();
        var bytes = Convert.FromBase64String(value.Replace('-','+').Replace('_','/') + "=");
        if (bytes.Length != 32 || Base64Url(bytes) != value) throw new FormatException();
        return bytes;
    }

    internal Pair(string text)
    {
        var p = text.Trim().Split('|');
        if (p.Length != 5 || p[0] is not ("SZ6" or "SZ11") ||
            !IPAddress.TryParse(p[1], out var ip) || ip.ToString() != p[1] ||
            !ushort.TryParse(p[2], out Port) || Port == 0) throw new FormatException();
        byte[] b = ip.GetAddressBytes();
        bool local = b.Length == 4 && (b[0] == 10 || b[0] == 192 && b[1] == 168 ||
                                      b[0] == 172 && b[1] >= 16 && b[1] <= 31);
#if LOOPBACK_TEST
        local = ip.Equals(IPAddress.Loopback);
#endif
        if (!local) throw new FormatException();
        Address = ip;
        Pin = Decode(p[3]);
        Decode(p[4]);
        Token = p[4];
        Restore = p[0] == "SZ11";
    }
}

internal sealed class Link : IDisposable
{
    readonly TcpClient client = new() { NoDelay = true };
    SslStream stream = null!;
    internal int Count { get; private set; }
    internal const int Chunk = 524288;
    internal const long MaxSize = 200L * 1024 * 1024;

    internal async Task Connect(Pair pair, CancellationToken cancel)
    {
        using var limit = CancellationTokenSource.CreateLinkedTokenSource(cancel);
        limit.CancelAfter(TimeSpan.FromSeconds(20));
        await client.ConnectAsync(pair.Address, pair.Port, limit.Token);
        stream = new SslStream(client.GetStream(), false, (_, cert, _, _) =>
            cert != null && CryptographicOperations.FixedTimeEquals(SHA256.HashData(cert.GetRawCertData()), pair.Pin));
        await stream.AuthenticateAsClientAsync(new SslClientAuthenticationOptions {
            TargetHost = pair.Address.ToString(), EnabledSslProtocols = SslProtocols.Tls12
        }, limit.Token);
        var hi = await Call((pair.Restore ? "RESTORE11 " : "SEND6 ") + pair.Token + " " + pair.Peer, cancel);
        if (hi.GetProperty("protocol").GetInt32() != (pair.Restore ? 11 : 6) ||
            hi.GetProperty("chunk").GetInt32() != Chunk) throw new InvalidDataException();
        if (pair.Restore) {
            Count = hi.GetProperty("count").GetInt32();
            if (Count is < 1 or > 50000) throw new InvalidDataException();
        }
    }

    // Windows frames the command only. BLOCK payload follows it without a second length.
    internal async Task<JsonElement> Call(string cmd, CancellationToken cancel, ReadOnlyMemory<byte> payload = default)
    {
        using var limit = CancellationTokenSource.CreateLinkedTokenSource(cancel);
        limit.CancelAfter(TimeSpan.FromMinutes(1));
        var token = limit.Token;
        byte[] command = Encoding.ASCII.GetBytes(cmd);
        if (command.Length is < 1 or > 2048) throw new InvalidDataException();
        byte[] header = new byte[4];
        BinaryPrimitives.WriteInt32BigEndian(header, command.Length);
        await stream.WriteAsync(header, token);
        await stream.WriteAsync(command, token);
        if (!payload.IsEmpty) await stream.WriteAsync(payload, token);
        await stream.ReadExactlyAsync(header, token);
        int length = BinaryPrimitives.ReadInt32BigEndian(header);
        if (length is < 1 or > 4194304) throw new InvalidDataException();
        var data = new byte[length];
        await stream.ReadExactlyAsync(data, token);
        using var json = JsonDocument.Parse(data);
        return json.RootElement.Clone();
    }

    public void Dispose() { stream?.Dispose(); client.Dispose(); }
}
