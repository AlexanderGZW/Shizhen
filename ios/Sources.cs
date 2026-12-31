using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using Foundation;
using Photos;
using PhotosUI;
using UIKit;

namespace Shizhen.Phone;

internal sealed record Source(string Name, NSUrl? FileUrl, PHAssetResource? Asset, long Modified)
{
    internal async Task<string> Send(Link link, string staging, Action<long> report, CancellationToken token)
    {
        if (FileUrl != null) {
            bool granted = FileUrl.StartAccessingSecurityScopedResource();
            try {
                string path = FileUrl.Path!;
                if (!File.Exists(path)) return "请先下载到本机";
                long time = new DateTimeOffset(File.GetLastWriteTimeUtc(path)).ToUnixTimeMilliseconds();
                return await Transfer.Send(link, Name, path, time, report, token);
            } finally {
                if (granted) FileUrl.StopAccessingSecurityScopedResource();
            }
        }

        if (Asset == null) return "照片未授权或不可用";
        string tmp = Path.Combine(staging, Guid.NewGuid().ToString("N") + ".export");
        try {
            using var request = new PHAssetResourceRequestOptions { NetworkAccessAllowed = false };
            using var url = NSUrl.FromFilename(tmp);
            try {
                await PHAssetResourceManager.DefaultManager.WriteDataAsync(Asset, url, request);
            } catch (NSErrorException) {
                return "无法导出，请先下载原片并检查权限";
            }
            token.ThrowIfCancellationRequested();
            return await Transfer.Send(link, Name, tmp, Modified, report, token);
        } finally { File.Delete(tmp); }
    }
}

internal sealed class FileChoice : UIDocumentPickerDelegate
{
    readonly Action<List<Source>> selected;
    internal FileChoice(Action<List<Source>> selected) => this.selected = selected;
    public override void DidPickDocument(UIDocumentPickerViewController picker, NSUrl[] urls)
    {
        selected(urls.Where(u => u.IsFileUrl && u.Path != null)
            .Select(u => new Source(Path.GetFileName(u.Path!), u, null, 0)).ToList());
    }
}

internal sealed class PhotoChoice : PHPickerViewControllerDelegate
{
    readonly Action<List<Source>> selected;
    internal PhotoChoice(Action<List<Source>> selected) => this.selected = selected;
    public override void DidFinishPicking(PHPickerViewController picker, PHPickerResult[] results)
    {
        picker.DismissViewController(true, null);
        if (results.Length == 0) return;
        List<Source> files = new();
        foreach (var row in results) {
            PHAsset? photo = null;
            if (row.AssetIdentifier is string id)
                photo = PHAsset.FetchAssetsUsingLocalIdentifiers(new[] { id }, null).FirstObject as PHAsset;
            var asset = photo == null ? null : PHAssetResource.GetAssetResources(photo)
                .FirstOrDefault(r => r.ResourceType == PHAssetResourceType.Photo);
            long ms = (long)((photo?.CreationDate?.SecondsSince1970 ?? 0) * 1000);
            files.Add(new Source(asset?.OriginalFilename ?? "不可用的照片", null, asset, ms));
        }
        selected(files);
    }
}
