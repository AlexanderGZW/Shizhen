using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using System.Threading.Tasks;

namespace Shizhen.Phone;

internal sealed record Original(int Slot, string Name, long Size, string Hash)
{
    internal bool Available => Size >= 16 && Size <= Link.MaxSize && Transfer.SafeName(Name);
}

internal sealed class Transfer
{
    readonly string spool, destination;
    internal Transfer(string spool, string destination)
    {
        this.spool = spool;
        this.destination = destination;
        Directory.CreateDirectory(spool);
        Directory.CreateDirectory(destination);
    }

    internal static bool SafeName(string name) =>
        name.Length is > 1 and <= 255 && !name.StartsWith('.') &&
        !name.Any(c => char.IsControl(c) || c is '/' or '\\' or ':') &&
        Encoding.UTF8.GetByteCount(name) <= 240 &&
        (" jpg jpeg jfif png webp bmp avif heic heif hif dng cr2 cr3 crw nef nrw arw sr2 srf raf rw2 orf pef srw 3fr fff iiq rwl mrw erf kdc dcr raw ")
            .Contains(" " + Path.GetExtension(name).TrimStart('.').ToLowerInvariant() + " ");

    internal static async Task<List<Original>> List(Link link, CancellationToken token)
    {
        var result = new List<Original>();
        while (result.Count < link.Count) {
            var r = await link.Call("LIST " + result.Count, token);
            var rows = r.GetProperty("items");
            if (r.GetProperty("offset").GetInt32() != result.Count || rows.GetArrayLength() is < 1 or > 128 ||
                result.Count + rows.GetArrayLength() > link.Count) throw new InvalidDataException();
            foreach (var row in rows.EnumerateArray()) {
                string hash = row.GetProperty("hash").GetString() ?? "";
                if (hash.Length != 64 || !hash.All(char.IsAsciiHexDigit)) throw new InvalidDataException();
                result.Add(new Original(result.Count, row.GetProperty("name").GetString() ?? "",
                    row.GetProperty("size").GetInt64(), hash.ToLowerInvariant()));
            }
        }
        return result;
    }

    static async Task<byte[]> Digest(string path, CancellationToken token)
    {
        using var file = File.OpenRead(path);
        return await SHA256.HashDataAsync(file, token);
    }
    static string Hex(byte[] b) => Convert.ToHexString(b).ToLowerInvariant();
    string Part(Original item) => Path.Combine(spool, item.Hash + ".part");
    internal long Saved(Original item) => File.Exists(Part(item)) ? new FileInfo(Part(item)).Length : 0;

    // The private checkpoint is keyed by content, so a new grant may reorder the list.
    internal async Task<string> Restore(Link link, Original item, Action<long> report, CancellationToken token)
    {
        if (!item.Available || item.Hash.Length != 64 || !item.Hash.All(char.IsAsciiHexDigit))
            throw new InvalidDataException();
        string part = Part(item);
        foreach (var existing in new DirectoryInfo(destination).EnumerateFiles()) {
            token.ThrowIfCancellationRequested();
            if (existing.Length == item.Size && !existing.Attributes.HasFlag(FileAttributes.ReparsePoint) &&
                Hex(await Digest(existing.FullName, token)) == item.Hash) {
                File.Delete(part);
                return "已有";
            }
        }

        long offset = Saved(item);
        if (offset > item.Size) { File.Delete(part); offset = 0; }
        while (true) {
            var start = await link.Call($"FETCH {item.Slot} {offset} {item.Hash}", token);
            if (start.GetProperty("status").GetString() != "ready") return "源文件已变更或不可用";
            if (start.GetProperty("hash").GetString() != item.Hash ||
                start.GetProperty("offset").GetInt64() != offset) throw new InvalidDataException();
            if (offset == 0 || CryptographicOperations.FixedTimeEquals(await Digest(part, token),
                start.GetProperty("prefix").GetBytesFromBase64())) break;
            File.Delete(part);
            offset = 0;
        }
        bool resumed = offset > 0;
        using (var output = new FileStream(part, FileMode.OpenOrCreate, FileAccess.Write, FileShare.None)) {
            output.Position = offset;
            while (offset < item.Size) {
                var row = await link.Call("READ " + offset, token);
                var bytes = row.GetProperty("block").GetBytesFromBase64();
                if (row.GetProperty("offset").GetInt64() != offset ||
                    bytes.Length != Math.Min(Link.Chunk, item.Size - offset) ||
                    !CryptographicOperations.FixedTimeEquals(SHA256.HashData(bytes), row.GetProperty("check").GetBytesFromBase64()))
                    throw new InvalidDataException();
                await output.WriteAsync(bytes, token);
                offset += bytes.Length;
                if (offset % (4L * 1024 * 1024) == 0) output.Flush(true);
                report(offset);
            }
            output.Flush(true);
        }
        if (Hex(await Digest(part, token)) != item.Hash) {
            File.Delete(part);
            throw new InvalidDataException();
        }
        token.ThrowIfCancellationRequested();
        string name = item.Name;
        for (int i = 2; ; i++) {
            string target = Path.Combine(destination, name);
            if (!File.Exists(target) && !Directory.Exists(target)) {
                File.Move(part, target, false);
                if (Hex(await Digest(target, CancellationToken.None)) != item.Hash) throw new InvalidDataException();
                return resumed ? "续传完成" : "已恢复";
            }
            name = $"{Path.GetFileNameWithoutExtension(item.Name)} ({i}){Path.GetExtension(item.Name)}";
        }
    }

    internal static async Task<string> Send(Link link, string name, string path, long mtime,
        Action<long> report, CancellationToken token)
    {
        if (!SafeName(name)) return "不支持的格式或文件名";
        using var file = File.OpenRead(path);
        if (file.Length is < 16 or > Link.MaxSize) return "大小超限";
        string hash = Hex(await SHA256.HashDataAsync(file, token));
        var encoded = Convert.ToBase64String(Encoding.UTF8.GetBytes(name));
        var offer = await link.Call($"OPEN {hash} {file.Length} {mtime} {encoded}", token);
        string? status = offer.GetProperty("status").GetString();
        if (status == "duplicate") return "已有";
        if (status != "ready") return status == "space" ? "电脑空间不足" : "电脑拒收";
        long offset = offer.GetProperty("offset").GetInt64();
        if (offset < 0 || offset > file.Length) throw new InvalidDataException();
        file.Position = offset;
        byte[] block = new byte[Link.Chunk];
        while (file.Position < file.Length) {
            int n = (int)Math.Min(block.Length, file.Length - file.Position);
            var chunk = block.AsMemory(0, n);
            await file.ReadExactlyAsync(chunk, token);
            var ack = await link.Call($"BLOCK {offset} {n}", token, chunk);
            if (ack.GetProperty("status").GetString() != "ok" ||
                ack.GetProperty("offset").GetInt64() != file.Position) throw new InvalidDataException();
            offset = file.Position;
            report(offset);
        }
        var done = await link.Call("SEAL", token);
        return done.GetProperty("status").GetString() == "saved" ? "已发送" : "电脑校验或保存失败";
    }
}
