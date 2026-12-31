using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using System.Threading.Tasks;

namespace Shizhen.Phone;

// Only visible original images travel between app containers. No preferences,
// security-scoped bookmarks, pairing records or private resumable downloads.
internal static class PhotoMigration
{
    const string Manifest = "Shizhen-v1.tsv";
    const int Limit = 50000;
    static readonly UTF8Encoding Utf8 = new(false, true);
    static bool Regular(FileInfo f) => f.Exists && (f.Attributes & FileAttributes.ReparsePoint) == 0 &&
        f.Length >= 16 && f.Length <= Link.MaxSize && Transfer.SafeName(f.Name);

    static async Task<string> Hash(string path, CancellationToken token)
    {
        using var input = File.OpenRead(path);
        return Convert.ToHexString(await SHA256.HashDataAsync(input, token));
    }

    static async Task CopyChecked(string source, string target, long size, string hash, CancellationToken token)
    {
        using (var input = File.OpenRead(source))
        using (var output = new FileStream(target, FileMode.CreateNew, FileAccess.Write, FileShare.None)) {
            byte[] buffer = new byte[131072];
            long remaining = size;
            while (remaining > 0) {
                int n = await input.ReadAsync(buffer.AsMemory(0,(int)Math.Min(buffer.Length,remaining)), token);
                if (n == 0) throw new InvalidDataException();
                await output.WriteAsync(buffer.AsMemory(0,n),token);
                remaining -= n;
            }
            if (input.ReadByte() != -1) throw new InvalidDataException();
            output.Flush(true);
        }
        if (await Hash(target, token) != hash) throw new InvalidDataException();
    }

    internal static async Task<(string Folder, int Count)> Export(string source, string parent,
        Action<int> report, CancellationToken token)
    {
        var files = new DirectoryInfo(source).EnumerateFiles().Where(Regular).Take(Limit+1).ToArray();
        if (files.Length is 0 or > Limit) throw new InvalidDataException();
        string folder = Path.Combine(parent, "Shizhen-"+DateTime.Now.ToString("yyyyMMdd-HHmmss")+"-"+Guid.NewGuid().ToString("N")[..6]);
        Directory.CreateDirectory(folder);
        int count = 0;
        var lines = new StringBuilder();
        foreach (var file in files) {
            token.ThrowIfCancellationRequested();
            string hash = await Hash(file.FullName, token);
            long size = file.Length;
            string temp = Path.Combine(folder,Guid.NewGuid().ToString("N")+".part");
            try {
                await CopyChecked(file.FullName, temp, size, hash, token);
                File.Move(temp, Path.Combine(folder,file.Name));
            } finally { File.Delete(temp); }
            lines.Append(hash).Append('\t').Append(file.Name).Append('\n');
            report(++count);
        }
        // Publish the completion marker only after all exported files were read back.
        string pending = Path.Combine(folder,"manifest.part");
        await File.WriteAllTextAsync(pending, lines.ToString(), Utf8, token);
        File.Move(pending,Path.Combine(folder,Manifest));
        return (folder,count);
    }

    internal static async Task<(int Added, int Skipped)> Import(string folder, string destination,
        string spool, Action<int> report, CancellationToken token)
    {
        var manifest = new FileInfo(Path.Combine(folder, Manifest));
        if (!manifest.Exists || manifest.Length is < 67 or > 16000000 ||
            manifest.Attributes.HasFlag(FileAttributes.ReparsePoint)) throw new InvalidDataException();
        var records = new List<(FileInfo File,string Hash)>();
        var names = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        using (var reader = new StreamReader(manifest.FullName, Utf8, false)) {
            while (await reader.ReadLineAsync(token) is string line) {
                if (records.Count >= Limit || line.Length <= 65 || line[64] != '\t' ||
                    !line[..64].All(char.IsAsciiHexDigit) || !Transfer.SafeName(line[65..]) ||
                    !names.Add(line[65..])) throw new InvalidDataException();
                var file = new FileInfo(Path.Combine(folder,line[65..]));
                if (!Regular(file)) throw new InvalidDataException();
                records.Add((file,line[..64].ToUpperInvariant()));
            }
        }
        if (records.Count == 0) throw new InvalidDataException();
        var known = new HashSet<string>();
        var sizes = records.Select(x=>x.File.Length).ToHashSet();
        foreach (var f in new DirectoryInfo(destination).EnumerateFiles().Where(Regular))
            if (sizes.Contains(f.Length)) known.Add(await Hash(f.FullName, token));
        int added = 0, skipped = 0;
        foreach (var (file,hash) in records) {
            token.ThrowIfCancellationRequested();
            if (known.Contains(hash)) {
                if (await Hash(file.FullName,token) != hash) throw new InvalidDataException();
                skipped++;
            } else {
                string tmp = Path.Combine(spool,Guid.NewGuid().ToString("N")+".export");
                try {
                    await CopyChecked(file.FullName,tmp,file.Length,hash,token);
                    string target = Path.Combine(destination,file.Name);
                    for (int i=2; File.Exists(target)||Directory.Exists(target); i++) {
                        string stem = Path.GetFileNameWithoutExtension(file.Name);
                        string name = $"{stem} ({i}){file.Extension}";
                        if (!Transfer.SafeName(name)) name = $"{hash[..16]} ({i}){file.Extension}";
                        target = Path.Combine(destination,name);
                    }
                    File.Move(tmp,target);
                    known.Add(hash);
                    added++;
                } finally { File.Delete(tmp); }
            }
            report(added+skipped);
        }
        return (added,skipped);
    }
}
