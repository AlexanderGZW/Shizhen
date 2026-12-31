using Shizhen.Phone;
using System.Security.Authentication;

static void Check(bool ok) { if (!ok) throw new InvalidDataException(); }
string code = Console.ReadLine()!;
var cancel = CancellationToken.None;
var up = new Pair(code);
Check(!Transfer.SafeName("../x.jpg") && !Transfer.SafeName("x.exe"));
try { _ = new Pair(code.Replace("SZ6|", "SZ10|")); throw new Exception(); }
catch (FormatException) { }
using (var bad = new Link()) {
    var fields = code.Split('|');
    fields[3] = new string('A',43);
    try { await bad.Connect(new Pair(string.Join('|',fields)), cancel); throw new Exception("pin"); }
    catch (AuthenticationException) { }
}
var jpg = new byte[Link.Chunk * 2 + 721];
new Random(73).NextBytes(jpg);
jpg[0]=255; jpg[1]=216; jpg[2]=255;
File.WriteAllBytes("source.jpg",jpg);
byte[] heic = "0000ftypheic123456789"u8.ToArray();
byte[] raw = "II000000000000000000"u8.ToArray();
if (Environment.GetEnvironmentVariable("SHIZHEN_HEIC_SAMPLE") is string heicPath) heic=File.ReadAllBytes(heicPath);
if (Environment.GetEnvironmentVariable("SHIZHEN_CR2_SAMPLE") is string rawPath) raw=File.ReadAllBytes(rawPath);
File.WriteAllBytes("source.heic",heic);
File.WriteAllBytes("source.cr2",raw);
using (var sender = new Link()) {
    await sender.Connect(up,cancel);
    Check(await Transfer.Send(sender,"旅行.jpg","source.jpg",0,_=>{},cancel)=="已发送");
    Check(await Transfer.Send(sender,"other.jpg","source.jpg",0,_=>{},cancel)=="已有");
    Check(await Transfer.Send(sender,"原片.heic","source.heic",0,_=>{},cancel)=="已发送");
    Check(await Transfer.Send(sender,"相机.cr2","source.cr2",0,_=>{},cancel)=="已发送");
    Check((await sender.Call("DONE",cancel)).GetProperty("status").GetString()=="done");
}
Console.WriteLine("PASS | pinned TLS, mode isolation, multi-block upload, duplicate content and Unicode names");
var down = new Pair(Console.ReadLine()!);
var store = new Transfer("parts","saved");
File.WriteAllText("saved/旅行.jpg","keep");
using (var receiver = new Link()) {
    await receiver.Connect(down,cancel);
    var items = await Transfer.List(receiver,cancel);
    Check(items.Count==3);
    var item = items.Single(x=>x.Name=="旅行.jpg");
    using var pause = new CancellationTokenSource();
    try { await store.Restore(receiver,item,_=>pause.Cancel(),pause.Token); throw new Exception("pause"); }
    catch (OperationCanceledException) { }
    Check(store.Saved(item)==Link.Chunk);
}
using (var retry = new Link()) {
    await retry.Connect(down,cancel);
    var items = await Transfer.List(retry,cancel);
    var item = items.Single(x=>x.Name=="旅行.jpg");
    var small = items.Single(x=>x.Name=="原片.heic");
    Check(await store.Restore(retry,item,_=>{},cancel)=="续传完成");
    File.WriteAllBytes("parts/"+small.Hash+".part",new byte[16]);
    Check(await store.Restore(retry,small,_=>{},cancel)=="已恢复");
    Check(await store.Restore(retry,item,_=>{},cancel)=="已有");
    Check(File.ReadAllBytes("saved/旅行 (2).jpg").SequenceEqual(jpg));
    Check(File.ReadAllText("saved/旅行.jpg")=="keep");
    Check(File.ReadAllBytes("saved/原片.heic").SequenceEqual(heic));
    Check(await store.Restore(retry,items.Single(x=>x.Name=="相机.cr2"),_=>{},cancel)=="已恢复");
    Check(File.ReadAllBytes("saved/相机.cr2").SequenceEqual(raw));
    Console.WriteLine($"PASS | HEIC {heic.Length} bytes, CR2 {raw.Length} bytes");
    Check(Directory.GetFiles("parts").Length==0);
    await retry.Call("CLOSE",cancel);
}
Console.WriteLine("PASS | batch original recovery, resume at 512 KiB, corrupt prefix restart, byte equality and collision handling");

// Exercise the actual migration code between two independent app containers.
Directory.CreateDirectory("portable");
Directory.CreateDirectory("store-documents");
Directory.CreateDirectory("store-parts");
File.WriteAllText("saved/incomplete.part", new string('a',64));
File.WriteAllText("saved/token.txt", new string('b',64));
File.WriteAllBytes("store-documents/原片.heic",jpg[..64]);
var export = await PhotoMigration.Export("saved","portable",_=>{},cancel);
Check(export.Count==3 && Directory.GetFiles(export.Folder).Length==4);
async Task<(int,int)> Import() =>
    await PhotoMigration.Import(export.Folder,"store-documents","store-parts",_=>{},cancel);
Check(await Import()==(3,0));
Check(File.ReadAllBytes("store-documents/原片.heic").SequenceEqual(jpg[..64]));
Check(File.ReadAllBytes("store-documents/原片 (2).heic").SequenceEqual(heic));
Check(File.ReadAllBytes("store-documents/相机.cr2").SequenceEqual(raw));
Check(await Import()==(0,3));
string manifest=Path.Combine(export.Folder,"Shizhen-v1.tsv");
var lines=File.ReadAllLines(manifest);
File.WriteAllText(manifest,new string('0',64)+"\t../escape.jpg\n");
try { await Import(); throw new Exception("accepted traversal"); } catch (InvalidDataException) { }
File.WriteAllLines(manifest,lines);
File.WriteAllBytes(Path.Combine(export.Folder,"相机.cr2"),jpg[..32]);
try { await Import(); throw new Exception("accepted corrupt source"); } catch (InvalidDataException) { }
Check(!File.Exists("escape.jpg") && Directory.GetFiles("store-documents").Length==4 &&
      Directory.GetFiles("store-parts").Length==0 && File.ReadAllBytes("saved/相机.cr2").SequenceEqual(raw));
Console.WriteLine("PASS | Beta to Store export, hash verification, dedup, collision, traversal, corruption, private files excluded");
