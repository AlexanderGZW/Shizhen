using System.Diagnostics;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;

static class AppleSetup
{
    const string Repo = "AlexanderGZW/Shizhen";
    const string EnvironmentName = "testflight";
    const string Branch = "ios/iphone-preview";
    const string KeyName = "Shizhen.TestFlight.AppleDistribution.v1";

    [STAThread]
    static int Main(string[] args)
    {
        Console.OutputEncoding = Encoding.UTF8;
        try {
            if (args.SequenceEqual(new[]{"--self-test"})) { SelfTest(); return 0; }
            Console.WriteLine("拾帧  /  TestFlight 签名助手\n");
            Console.WriteLine("1   在本机创建证书请求 CSR（无需联网）");
            Console.WriteLine("2   核对分发证书，配置签名 Secrets");
            Console.WriteLine("3   配置 App Store Connect 上传 Secrets");
            Console.WriteLine("直接按回车退出。请勿输入 Apple 账号密码。");
            switch (Read("选择步骤")) {
                case "1": Request(); break;
                case "2": Sign(); break;
                case "3": Upload(); break;
                default: return 0;
            }
        } catch (OperationCanceledException) {
            Console.WriteLine("已取消。");
        } catch (Exception e) {
            Console.WriteLine(e is InvalidDataException ? e.Message :
                "未完成。请检查文件类型、Windows 用户、网络及 GitHub CLI 登录状态。");
            Console.WriteLine("按回车关闭。");
            Console.ReadLine();
            return 1;
        }
        Console.WriteLine("按回车关闭。");
        Console.ReadLine();
        return 0;
    }

    static string Read(string label)
    {
        Console.Write(label+" > ");
        return Console.ReadLine()?.Trim() ?? "";
    }

    static CngKey CreateKey(string name)
    {
        var p = new CngKeyCreationParameters {
            Provider = CngProvider.MicrosoftSoftwareKeyStorageProvider,
            ExportPolicy = CngExportPolicies.AllowExport | CngExportPolicies.AllowPlaintextExport,
            KeyUsage = CngKeyUsages.Signing
        };
        p.Parameters.Add(new CngProperty("Length", BitConverter.GetBytes(2048), CngPropertyOptions.None));
        return CngKey.Create(CngAlgorithm.Rsa, name, p);
    }

    static CertificateRequest MakeRequest(RSA rsa, string email)
    {
        var subject = new X500DistinguishedNameBuilder();
        subject.AddCommonName("Shizhen Distribution");
        subject.AddEmailAddress(email);
        return new CertificateRequest(subject.Build(), rsa, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
    }

    static void Request()
    {
        string email = Read("Apple 开发者联系邮箱，仅用于 CSR");
        if (!System.Net.Mail.MailAddress.TryCreate(email, out var addr) || addr.Address != email)
            throw new InvalidDataException("邮箱格式不正确。");
        string dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "ShizhenSigning");
        Directory.CreateDirectory(dir);
        using var key = CngKey.Exists(KeyName) ? CngKey.Open(KeyName) : CreateKey(KeyName);
        using var rsa = new RSACng(key);
        var path = Path.Combine(dir, "Shizhen-"+Guid.NewGuid().ToString("N")[..8]+".certSigningRequest");
        File.WriteAllText(path, MakeRequest(rsa,email).CreateSigningRequestPem(), Encoding.ASCII);
        Console.WriteLine("请将选中的 CSR 上传到 Apple 开发者网站。私钥保留在当前 Windows 用户的密钥存储中，第二步请用同一台电脑和用户。");
        Console.WriteLine(path);
        Process.Start("explorer.exe", "/select,\""+path+"\"");
    }

    static string Pick(string label, string extension)
    {
        using var dlg = new OpenFileDialog {
            Title = label, Filter = label+"|*."+extension, CheckFileExists = true, Multiselect = false
        };
        if (dlg.ShowDialog() != DialogResult.OK) throw new OperationCanceledException();
        return dlg.FileName;
    }

    static byte[] P12(X509Certificate2 cert, RSA rsa, string password)
    {
        using var pub = cert.GetRSAPublicKey();
        if (pub == null || !pub.ExportSubjectPublicKeyInfo().SequenceEqual(rsa.ExportSubjectPublicKeyInfo()))
            throw new InvalidDataException("证书与本机 CSR 不匹配，请选择用第一步的请求签发的分发证书。");
        using var paired = cert.CopyWithPrivateKey(rsa);
        return paired.Export(X509ContentType.Pkcs12,password);
    }

    static void Sign()
    {
        if (!CngKey.Exists(KeyName)) throw new InvalidDataException("请回到生成 CSR 的 Windows 账户，或先完成第一步。");
        using var key = CngKey.Open(KeyName);
        using var rsa = new RSACng(key);
        using var cert = new X509Certificate2(Pick("选择 Apple Distribution 证书","cer"));
        if (!cert.GetNameInfo(X509NameType.SimpleName,false).StartsWith("Apple Distribution:", StringComparison.Ordinal)
            || cert.NotAfter <= DateTime.Now || cert.NotBefore > DateTime.Now)
            throw new InvalidDataException("请选择有效的 Apple Distribution 证书。");
        var profile = File.ReadAllBytes(Pick("选择 App Store Connect 描述文件","mobileprovision"));
        string password = Convert.ToHexString(RandomNumberGenerator.GetBytes(32));
        var p12 = P12(cert,rsa,password);
        Configure(new() {
            ["IOS_P12_B64"] = Convert.ToBase64String(p12),
            ["IOS_P12_PASSWORD"] = password,
            ["IOS_PROFILE_B64"] = Convert.ToBase64String(profile)
        });
    }

    static void Upload()
    {
        string path = Pick("选择 App Store Connect 团队密钥 AuthKey_XXXXXXXXXX.p8","p8");
        string id = Path.GetFileNameWithoutExtension(path).Replace("AuthKey_", "");
        if (!Regex.IsMatch(id, "^[A-Z0-9]{10}$")) id = Read("Key ID");
        if (!Regex.IsMatch(id, "^[A-Z0-9]{10}$")) throw new InvalidDataException("Key ID 格式无效。");
        if (!Guid.TryParseExact(Read("Issuer ID（不是 Team ID）"),"D",out var issuer))
            throw new InvalidDataException("Issuer ID 格式无效。");
        var data = File.ReadAllBytes(path);
        using var key = ECDsa.Create();
        key.ImportFromPem(Encoding.ASCII.GetString(data));
        if (key.KeySize != 256 || !Encoding.ASCII.GetString(data).Contains("BEGIN PRIVATE KEY"))
            throw new InvalidDataException("请选择原始 .p8 私钥。");
        Configure(new() {
            ["ASC_KEY_ID"] = id, ["ASC_ISSUER_ID"] = issuer.ToString(),
            ["ASC_KEY_B64"] = Convert.ToBase64String(data)
        });
    }

    // Use stdin instead of command-line arguments or a plaintext environment file.
    static string Gh(string[] args, string? secret = null)
    {
        var root = Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles);
        var gh = Path.Combine(root,"GitHub CLI","gh.exe");
        if (!File.Exists(gh)) throw new InvalidDataException("未找到 GitHub CLI。请按指南安装官方 Windows x64 版。");
        var info = new ProcessStartInfo(gh) {
            UseShellExecute=false, RedirectStandardInput=true, RedirectStandardOutput=true,
            RedirectStandardError=true, StandardInputEncoding=new UTF8Encoding(false)
        };
        info.Environment["GH_HOST"]="github.com";
        info.Environment["GH_PROMPT_DISABLED"]="1";
        foreach (string arg in args) info.ArgumentList.Add(arg);
        using var child = Process.Start(info)!;
        var stdout = child.StandardOutput.ReadToEndAsync();
        var stderr = child.StandardError.ReadToEndAsync();
        if (secret != null) child.StandardInput.Write(secret);
        child.StandardInput.Close();
        if (!child.WaitForExit(60000)) { child.Kill(); throw new InvalidDataException("GitHub 操作超时，请重试此步骤。"); }
        if (child.ExitCode != 0) throw new InvalidDataException("GitHub 设置失败。请检查 gh 登录、仓库管理权限和 testflight 环境。部分值可能已更新，请完整重试本步骤。");
        return stdout.GetAwaiter().GetResult();
    }

    static void Configure(Dictionary<string,string> values)
    {
        if (values.Values.Any(v=>v.Length is 0 or > 49152))
            throw new InvalidDataException("签名材料为空或超出 GitHub 单项限制。");
        string url = $"repos/{Repo}/environments/{EnvironmentName}";
        using var config = JsonDocument.Parse(Gh(["api",url]));
        using var rules = JsonDocument.Parse(Gh(["api",url+"/deployment-branch-policies"]));
        var d = config.RootElement;
        var r = rules.RootElement;
        if (!d.TryGetProperty("deployment_branch_policy", out var policy) || policy.ValueKind != JsonValueKind.Object ||
            !policy.GetProperty("custom_branch_policies").GetBoolean() ||
            r.GetProperty("total_count").GetInt32() != 1 ||
            r.GetProperty("branch_policies")[0].GetProperty("name").GetString() != Branch ||
            r.GetProperty("branch_policies")[0].GetProperty("type").GetString() != "branch" ||
            !d.GetProperty("protection_rules").EnumerateArray().Any(x=>x.GetProperty("type").GetString()=="required_reviewers"))
            throw new InvalidDataException("公开仓库的 testflight 环境需指定审批人，并仅允许 ios/iphone-preview 分支。请按指南设置。");

        Console.WriteLine($"将创建或更新 GitHub {Repo} / {EnvironmentName} 环境中的 {string.Join(", ", values.Keys)}。");
        Console.WriteLine("不会上传到 Apple。请只批准自己已核对过的代码。");
        if (Read("输入 YES 确认") != "YES") throw new OperationCanceledException();
        foreach (var (name,value) in values) {
            Gh(["secret","set",name,"--repo",Repo,"--env",EnvironmentName],value);
            Console.WriteLine(name+" 已配置");
        }
    }

    static void SelfTest()
    {
        string name = "Shizhen.SelfTest."+Guid.NewGuid().ToString("N");
        using var key = CreateKey(name);
        try {
            using var opened = CngKey.Open(name);
            using var rsa = new RSACng(opened);
            var req = MakeRequest(rsa,"test@example.com");
            var parsed = CertificateRequest.LoadSigningRequestPem(req.CreateSigningRequestPem(),HashAlgorithmName.SHA256);
            if (!parsed.SubjectName.Name!.Contains("Shizhen")) throw new Exception();
            using var temp = req.CreateSelfSigned(DateTimeOffset.Now.AddMinutes(-2),DateTimeOffset.Now.AddDays(1));
            using var cert = new X509Certificate2(temp.RawData);
            string password = Convert.ToHexString(RandomNumberGenerator.GetBytes(32));
            using var check = new X509Certificate2(P12(cert,rsa,password),password,X509KeyStorageFlags.EphemeralKeySet);
            if (!check.HasPrivateKey || check.Thumbprint != cert.Thumbprint) throw new Exception();
            using var wrong = RSA.Create(2048);
            try { P12(cert,wrong,password); throw new Exception(); } catch (InvalidDataException) { }
            Console.WriteLine("PASS | temporary Windows key, CSR, encrypted P12 round trip and mismatched key rejection");
        } finally { key.Delete(); }
    }
}
