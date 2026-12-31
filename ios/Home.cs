using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using AVFoundation;
using Foundation;
using Photos;
using PhotosUI;
using UIKit;
using UniformTypeIdentifiers;

namespace Shizhen.Phone;

internal sealed class Home : UITableViewController
{
    readonly string spool = Path.Combine(NSSearchPath.GetDirectories(NSSearchPathDirectory.ApplicationSupportDirectory, NSSearchPathDomain.User, true)[0], "ShizhenParts");
    readonly string output = Path.Combine(NSSearchPath.GetDirectories(NSSearchPathDirectory.DocumentDirectory, NSSearchPathDomain.User, true)[0], "拾帧恢复");
    Transfer store = null!;
    Rows rows = null!;
    PhotoChoice photoChoice = null!;
    FileChoice fileChoice = null!;
    CancellationTokenSource? job;
    Pair? pair;
    string notice = "在电脑打开「手机互联」，选择接收原片或恢复原片到手机。";
    List<Original> originals = new();
    List<Source> sources = new();
    readonly HashSet<int> chosen = new();
    readonly Dictionary<int,string> results = new();
    bool downloading => pair?.Restore == true;
    int Count => downloading ? originals.Count : sources.Count;
    bool Valid(int i) => downloading ? originals[i].Available :
        (sources[i].FileUrl != null || sources[i].Asset != null) && Transfer.SafeName(sources[i].Name);
    bool ready;

    internal Home() : base(UITableViewStyle.InsetGrouped) { }

    public override void ViewDidLoad()
    {
        base.ViewDidLoad();
        rows = new Rows(this);
        TableView.Source = rows;
        TableView.RowHeight = UITableView.AutomaticDimension;
        TableView.EstimatedRowHeight = 76;
        photoChoice = new PhotoChoice(OnSelection);
        fileChoice = new FileChoice(OnSelection);
        try {
            store = new Transfer(spool, output);
            NSFileManager.SetSkipBackupAttribute(spool, true);
            NSFileManager.SetSkipBackupAttribute(output, true);
            foreach (var file in Directory.EnumerateFiles(spool, "*.export")) File.Delete(file);
            ready = true;
        } catch { notice = "存储不可用，请检查可用空间后重启。"; }
        Refresh();
    }

    static string Size(long n) => n >= 1048576 ? $"{n / 1048576.0:0.00} MiB" : $"{(n+1023)/1024} KiB";

    record Row(string Title, string Note, string Icon, Action? Tap, bool Selected = false);
    readonly List<Row> menu = new();
    void Add(string title, string note, string icon, Action? tap = null) =>
        menu.Add(new Row(title, note, icon, tap));

    void Refresh()
    {
        Title = pair == null ? "拾帧" : downloading ? "原片恢复" : "发送原片";
        menu.Clear();
        Add(pair == null ? "局域网原片互传" : "电脑  " + pair.Address, notice, "desktopcomputer");
        if (job != null) {
            Add("暂停传输", "保留已完成的文件和续传进度", "pause.circle.fill", () => job?.Cancel());
        } else if (ready) {
            if (pair == null) {
                Add("扫描电脑二维码", "两台设备需接入同一可信局域网", "qrcode.viewfinder", Scan);
                Add("粘贴配对串", "可在电脑配对窗口展开查看", "doc.on.clipboard", Paste);
                Add("已恢复的原片", "在「文件 → 我的 iPhone → 拾帧 → 拾帧恢复」查看。卸载应用前请另存。", "folder");
                if (Directory.EnumerateFiles(spool, "*.part").Any())
                    Add("清除下载断点", "不影响已恢复的原片", "trash", () => Confirm("清除未完成的下载？", "下次需要从头恢复。", () => {
                        try { foreach (var f in Directory.EnumerateFiles(spool, "*.part")) File.Delete(f); notice = "断点已清除"; }
                        catch { notice = "断点清理失败，请检查存储。"; }
                        Refresh();
                    }));
            } else {
                if (!downloading) {
                    Add("从照片选择", "仅发送本机的原始静态照片，不含实况视频或编辑效果", "photo.on.rectangle", Photos);
                    Add("从文件选择", "可选择已下载的 HEIC、RAW 和其他图片", "folder", Files);
                } else if (Count == 0) {
                    Add("重新获取清单", "请确认电脑仍在共享", "arrow.clockwise", Load);
                }
                if (Count > 0) {
                    string total = downloading ? "  ·  " + Size(chosen.Sum(i => originals[i].Size)) : "";
                    Add((downloading ? "恢复" : "发送") + $" {chosen.Count} 张" + total,
                        "单张最多 200 MiB，请保持页面打开", "arrow.up.arrow.down.circle.fill", Start);
                    Add(chosen.Count == 0 ? "全选可用文件" : "取消全选", "点下方文件可单独勾选", "checkmark.circle", ToggleAll);
                }
                Add("断开连接", "未完成的恢复可重新扫码继续", "xmark.circle", End);
            }
        }
        TableView.ReloadData();
    }

    void ToggleAll()
    {
        if (chosen.Count > 0) chosen.Clear();
        else for (int i=0; i<Count; i++) if (Valid(i)) chosen.Add(i);
        Refresh();
    }

    Row Item(int index)
    {
        string title = downloading ? originals[index].Name : sources[index].Name;
        string note = downloading ? Size(originals[index].Size) : "原片";
        if (!Valid(index)) note = "无权限、格式不支持或大小超限";
        else if (results.TryGetValue(index, out string? status)) note += "  ·  " + status;
        else if (downloading && store.Saved(originals[index]) is long saved && saved > 0) note += "  ·  可续传 " + Size(saved);
        return new Row(title, note, "photo", Valid(index) ? () => {
            if (!chosen.Add(index)) chosen.Remove(index);
            Refresh();
        } : null, chosen.Contains(index));
    }

    sealed class Rows : UITableViewSource
    {
        readonly Home home;
        internal Rows(Home home) => this.home = home;
        public override nint NumberOfSections(UITableView table) => home.Count > 0 && home.job == null ? 2 : 1;
        public override nint RowsInSection(UITableView table, nint section) => section == 0 ? home.menu.Count : home.Count;
        public override string? TitleForHeader(UITableView table, nint section) => section == 0 ? null : $"文件清单   ·   {home.Count}";
        Row Entry(NSIndexPath p) => p.Section == 0 ? home.menu[p.Row] : home.Item(p.Row);
        public override UITableViewCell GetCell(UITableView table, NSIndexPath path)
        {
            var row = Entry(path);
            var cell = table.DequeueReusableCell("row") ?? new UITableViewCell(UITableViewCellStyle.Subtitle,"row");
            cell.TextLabel!.Text = row.Title;
            cell.TextLabel.Lines = 2;
            cell.DetailTextLabel!.Text = row.Note;
            cell.DetailTextLabel.TextColor = UIColor.SecondaryLabel;
            cell.DetailTextLabel.Lines = 0;
            cell.ImageView!.Image = UIImage.GetSystemImage(row.Icon);
            cell.Accessory = row.Selected ? UITableViewCellAccessory.Checkmark : UITableViewCellAccessory.None;
            cell.SelectionStyle = row.Tap == null ? UITableViewCellSelectionStyle.None : UITableViewCellSelectionStyle.Default;
            return cell;
        }
        public override void RowSelected(UITableView table, NSIndexPath path)
        {
            table.DeselectRow(path, true);
            Entry(path).Tap?.Invoke();
        }
    }

    void Confirm(string title, string note, Action ok)
    {
        var alert = UIAlertController.Create(title, note, UIAlertControllerStyle.Alert);
        alert.AddAction(UIAlertAction.Create("取消", UIAlertActionStyle.Cancel, null));
        alert.AddAction(UIAlertAction.Create("确认", UIAlertActionStyle.Default, _ => ok()));
        PresentViewController(alert,true,null);
    }

    void Paste()
    {
        var alert = UIAlertController.Create("粘贴电脑配对串", "仅使用自己电脑显示的临时配对串", UIAlertControllerStyle.Alert);
        alert.AddTextField(field => { field.SecureTextEntry = true; field.Placeholder = "SZ6 或 SZ11"; });
        alert.AddAction(UIAlertAction.Create("取消", UIAlertActionStyle.Cancel, null));
        alert.AddAction(UIAlertAction.Create("连接", UIAlertActionStyle.Default, _ => Join(alert.TextFields![0].Text ?? "")));
        PresentViewController(alert,true,null);
    }

    async void Scan()
    {
        if (!await AVCaptureDevice.RequestAccessForMediaTypeAsync(AVAuthorizationMediaType.Video)) {
            notice = "无法使用相机，也可以粘贴配对串。"; Refresh(); return;
        }
        PresentViewController(new UINavigationController(new Scanner(Join)), true, null);
    }

    void Join(string code)
    {
        try { pair = new Pair(code); Load(); }
        catch (FormatException) { notice = "请使用「接收原片」或「恢复原片到手机」的局域网配对码。"; Refresh(); }
    }

    void Load() => Run(async token => {
        await Connect(token);
        if (downloading) {
            var list = await Transfer.List(link!,token);
            originals = list;
            for (int i=0; i<Count; i++)
                if (Valid(i) && store.Saved(originals[i]) > 0) chosen.Add(i);
            notice = "勾选要恢复的原片，已有断点已预选。";
        } else notice = "已连接。请先选择要传给电脑的照片。";
    });

    Link? link;
    async Task Connect(CancellationToken token)
    {
        link?.Dispose();
        link = new Link();
        await link.Connect(pair!, token);
    }

    async void Photos()
    {
        var access = await PHPhotoLibrary.RequestAuthorizationAsync(PHAccessLevel.ReadWrite);
        if (access is not (PHAuthorizationStatus.Authorized or PHAuthorizationStatus.Limited)) {
            notice = "未授权照片。可在系统设置中允许访问部分照片，或从文件选择。"; Refresh(); return;
        }
        var options = new PHPickerConfiguration(PHPhotoLibrary.SharedPhotoLibrary) {
            SelectionLimit = 200, Filter = PHPickerFilter.ImagesFilter
        };
        PresentViewController(new PHPickerViewController(options) { Delegate = photoChoice },true,null);
    }
    void Files()
    {
        var picker = new UIDocumentPickerViewController(new[] { UTTypes.Image }, false) {
            AllowsMultipleSelection = true, Delegate = fileChoice
        };
        PresentViewController(picker,true,null);
    }
    void OnSelection(List<Source> files)
    {
        if (pair == null || downloading || job != null) return;
        sources = files;
        chosen.Clear(); results.Clear();
        notice = "已选中可发送的照片。请核对内容后确认发送。";
        ToggleAll();
    }

    void Start()
    {
        if (chosen.Count == 0) { notice = "请先勾选文件。"; Refresh(); return; }
        Confirm((downloading ? "恢复" : "发送") + $" {chosen.Count} 张原片？",
            (downloading ? "保存到「我的 iPhone → 拾帧 → 拾帧恢复」，相同内容跳过，同名文件自动编号。"
                         : $"将所选原始文件发送到电脑 {pair!.Address}。") +
            "原片可能包含拍摄地点。请保持应用在前台。", () => Run(Batch));
    }

    async Task Batch(CancellationToken token)
    {
        await Connect(token);
        int ok = 0, duplicate = 0, errors = 0;
        var batch = chosen.OrderBy(i => i).ToArray();
        for (int k=0; k<batch.Length; k++) {
            token.ThrowIfCancellationRequested();
            int i = batch[k];
            string file = downloading ? originals[i].Name : sources[i].Name;
            string title = $"第 {k+1} / {batch.Length} 张  ·  {file}";
            notice = title; Refresh();
            var progress = new Progress<long>(n => {
                if (job?.Token == token && !token.IsCancellationRequested && notice.StartsWith(title)) {
                    notice = title + "\n已传输 " + Size(n);
                    Refresh();
                }
            });
            string result = await Task.Run(async () => {
                Action<long> report = ((IProgress<long>)progress).Report;
                if (downloading) return await store.Restore(link!, originals[i], report, token);
                return await sources[i].Send(link!, spool, report, token);
            }, token);
            results[i] = result;
            if (result == "已有") duplicate++;
            else if (result is "已发送" or "已恢复" or "续传完成") ok++;
            else { errors++; continue; }
            chosen.Remove(i);
        }
        notice = $"完成 {ok} 张  ·  已有 {duplicate} 张  ·  失败 {errors} 张";
        if (errors == 0 && !downloading) {
            await link!.Call("DONE", token);
            Reset();
        } else if (downloading && errors == 0) notice += "\n在「文件 → 我的 iPhone → 拾帧 → 拾帧恢复」查看。";
    }

    void End() => Run(async token => {
        try {
            if (link == null) await Connect(token);
            await link!.Call(downloading ? "CLOSE" : "DONE",token);
            notice = "已断开。电脑和手机上的原片均保留。";
        } catch { notice = "本机已断开，请在电脑结束共享。"; }
        finally { Reset(); }
    });

    void Reset()
    {
        link?.Dispose(); link = null; pair = null;
        originals.Clear(); sources.Clear(); chosen.Clear(); results.Clear();
    }

    async void Run(Func<CancellationToken,Task> action)
    {
        if (job != null) return;
        job = new CancellationTokenSource();
        UIApplication.SharedApplication.IdleTimerDisabled = true;
        notice = "正在连接电脑…"; Refresh();
        try { await action(job.Token); }
        catch (Exception e) {
            notice = job.IsCancellationRequested ? "已暂停。再次开始可继续传输。" :
                e is InvalidDataException ? "完整性校验失败，已停止传输。请检查文件后重试。" :
                "连接或读写失败，请核对局域网权限、电脑授权和剩余空间，再重试。";
            link?.Dispose(); link = null;
            if (Count == 0) Reset();
        } finally {
            job.Dispose(); job = null;
            UIApplication.SharedApplication.IdleTimerDisabled = false;
            Refresh();
        }
    }
}
