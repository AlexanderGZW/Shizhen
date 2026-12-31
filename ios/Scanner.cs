using System;
using System.Linq;
using AVFoundation;
using CoreFoundation;
using UIKit;

namespace Shizhen.Phone;

internal sealed class Scanner : UIViewController
{
    readonly Action<string> found;
    readonly AVCaptureSession capture = new();
    readonly DispatchQueue worker = new("app.shizhen.scan");
    AVCaptureVideoPreviewLayer? preview;
    Reader? reader;
    bool done;

    internal Scanner(Action<string> found) { this.found = found; Title = "扫描电脑配对码"; }

    public override void ViewDidLoad()
    {
        base.ViewDidLoad();
        NavigationItem.LeftBarButtonItem = new UIBarButtonItem(UIBarButtonSystemItem.Cancel, (_,_) =>
            DismissViewController(true, null));
        var camera = AVCaptureDevice.GetDefaultDevice(AVMediaTypes.Video);
        var input = camera == null ? null : AVCaptureDeviceInput.FromDevice(camera, out _);
        var output = new AVCaptureMetadataOutput();
        if (input == null || !capture.CanAddInput(input)) { Title = "相机不可用，请粘贴配对串"; return; }
        capture.AddInput(input);
        if (!capture.CanAddOutput(output)) { Title = "请改用配对串"; return; }
        capture.AddOutput(output);
        reader = new Reader(text => {
            if (done || !text.StartsWith("SZ", StringComparison.Ordinal)) return;
            done = true;
            DismissViewController(true, () => found(text));
        });
        output.SetDelegate(reader, DispatchQueue.MainQueue);
        if (!output.AvailableMetadataObjectTypes.HasFlag(AVMetadataObjectType.QRCode)) {
            Title = "请改用配对串"; return;
        }
        output.MetadataObjectTypes = AVMetadataObjectType.QRCode;
        preview = AVCaptureVideoPreviewLayer.FromSession(capture);
        preview.VideoGravity = AVLayerVideoGravity.ResizeAspectFill;
        View!.Layer.AddSublayer(preview);
        worker.DispatchAsync(capture.StartRunning);
    }

    public override void ViewDidLayoutSubviews()
    {
        base.ViewDidLayoutSubviews();
        if (preview != null) preview.Frame = View!.Bounds;
    }

    public override void ViewDidDisappear(bool animated)
    {
        base.ViewDidDisappear(animated);
        done = true;
        worker.DispatchAsync(capture.StopRunning);
    }

    sealed class Reader : AVCaptureMetadataOutputObjectsDelegate
    {
        readonly Action<string> callback;
        internal Reader(Action<string> callback) => this.callback = callback;
        public override void DidOutputMetadataObjects(AVCaptureMetadataOutput output,
            AVMetadataObject[] objects, AVCaptureConnection connection)
        {
            if (objects.OfType<AVMetadataMachineReadableCodeObject>().FirstOrDefault()?.StringValue is string s)
                callback(s);
        }
    }
}
