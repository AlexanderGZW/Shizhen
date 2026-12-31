# 拾帧 · 在 Windows 和 iPhone 上配置 TestFlight

先完成第一步，等 Apple 会员资格生效再继续。你不需要购买 Mac。构建使用 GitHub 托管的 macOS 机器。本流程只向 App Store Connect 上传内测构建，不提交 App Store 正式上架审核，也不邀请外部用户。

**请勿**把 Apple 密码、双重认证验证码、身份证照片、私钥、证书、描述文件或任何 Secrets 发到聊天、公开仓库和截图里。身份验证和付款由你本人在 Apple 界面完成。不要从陌生人手中购买共享开发者账号或证书。

## 1 · 在 iPhone 上注册

- [ ] 先确认发布主体。个人开发者的法定姓名会显示为供应商。如果希望以公司名义发布，先确认公司是否符合组织注册条件，准备法定授权和邓白氏编码等材料。请先阅读 [Apple 注册指南](https://developer.apple.com/cn/help/account/membership/enrolling-in-the-app/)。
- [ ] 登录 iCloud，启用锁屏密码或面容 ID，确认 Apple 账户已开启双重认证，更新受信任手机号。准备本人证件和付款方式。全程使用同一部手机。
- [ ] 从 App Store 安装 [Apple Developer](https://apps.apple.com/cn/app/apple-developer/id640199958) 和 [TestFlight](https://apps.apple.com/cn/app/testflight/id899247664)。打开 Apple Developer，在「账户」登录并阅读协议，选择「现在注册 → 继续」。
- [ ] 在中国大陆以个人身份申请时，按照 Apple 的提示验证本人身份，填写姓名和地址，确认实体类型，再决定是否付费。官方说明列出的中国大陆年费为 ¥688，按年自动续订，实际以你账户的结算页为准。其他地区请按当地页面执行。[Apple 会员费用说明](https://developer.apple.com/cn/help/account/membership/program-enrollment/)
- [ ] 收到开通通知后，登录 [开发者账户](https://developer.apple.com/account/) 和 [App Store Connect](https://appstoreconnect.apple.com/)，按提示查看并处理待签协议。能看到会员信息及证书入口再做下一步。仅下载 App 或免费注册还不够。

## 2 · 在电脑创建应用记录

1. 打开 [Identifiers](https://developer.apple.com/account/resources/identifiers/list)，点加号，选择 App IDs → App。Description 可以填 Shizhen，选择 Explicit，Bundle ID 填 `app.shizhen.lan.ios`。暂时保持能力默认值。核对后注册。[官方说明](https://developer.apple.com/cn/help/account/identifiers/register-an-app-id/)
2. 若 ID 被占用，请暂停，先改用自己可注册的唯一字符串，并同步修改 ios/Shizhen.csproj 的 ApplicationId，避免应用记录与签名错配。不要注册通配符 ID。
3. 打开 [我的 App](https://appstoreconnect.apple.com/apps)，点加号 → 新建 App。平台选 iOS，名称可用「拾帧」或可注册的其他名称，主要语言选简体中文，选择上一步的套装 ID，SKU 可用 `SHIZHEN-IOS-001`。确认后创建。[官方说明](https://developer.apple.com/cn/help/app-store-connect/create-an-app-record/add-a-new-app/)

## 3 · Windows 创建证书和描述文件

1. 解压 Windows 助手压缩包到专用目录，保留 EXE 旁的 DLL 和 JSON。若从源码构建，请在仓库根目录使用 .NET 8 SDK 执行 `dotnet run --project tools/AppleSetup`。助手为未签名内测工具，只运行你核对过的版本。
2. 打开 AppleSetup.exe，输入 **1**，按提示输入开发者联系邮箱。它在当前 Windows 用户的密钥存储中创建或复用 RSA 签名密钥，并在 `%LOCALAPPDATA%\ShizhenSigning` 生成 CSR 文件。请保留这个 Windows 用户配置，不要重装后再找私钥。
3. 到 [Certificates](https://developer.apple.com/account/resources/certificates/list)，点加号，选择 **Apple Distribution**，上传刚刚选中的 .certSigningRequest，下载签发的 .cer。别选开发证书。如果提示证书名额已满，请先核对团队现有用途，不要直接撤销旧证书。
4. 到 [Profiles](https://developer.apple.com/account/resources/profiles/list)，点加号，在 Distribution 里选择 **App Store Connect**，选择上面的精确 App ID 和刚创建的分发证书，名称如 Shizhen TestFlight，生成并下载 .mobileprovision。无需填写 iPhone UDID。[官方说明](https://developer.apple.com/cn/help/account/provisioning-profiles/create-an-app-store-provisioning-profile/)
5. 将下载的材料保存在仓库外的受保护目录。签名助手绑定生成请求时的本机 Windows 用户。若要迁移电脑，应提前妥善备份签名身份或安排重新签发。

## 4 · 在 GitHub 建立受保护的 testflight 环境

1. 登录有仓库管理权限的 GitHub 账号。进入 [Settings → Environments](https://github.com/AlexanderGZW/Shizhen/settings/environments)，新建名为 `testflight` 的环境。
2. 在 Deployment branches and tags 选择 **Selected branches and tags**，只添加一条 Branch 规则 `ios/iphone-preview`。不要添加通配符或标签。
3. 启用 **Required reviewers**，添加你自己或可信维护者。独自管理时保留允许自己审批，否则请另一位指定审核人审批。保存规则。公开仓库的助手会先检查这两项配置，再允许写入密钥。[GitHub 环境保护说明](https://docs.github.com/en/actions/how-tos/deploy/configure-and-manage-deployments/manage-environments)
4. 在 Windows 安装官方 [GitHub CLI](https://cli.github.com/) 的默认 x64 版本。也可以在 PowerShell 执行以下第一行。安装完成后重新打开 PowerShell 再执行后两行，通过浏览器登录 GitHub。电脑已配置 SSH 时无需覆盖现有 SSH 密钥。

```powershell
winget install --id GitHub.cli -e
gh auth login --hostname github.com --git-protocol ssh --skip-ssh-key --web
gh auth status
```

5. 再次打开 AppleSetup.exe 选 **2**，依次选 .cer 和 .mobileprovision。核对目标必须是 `AlexanderGZW/Shizhen` 的 `testflight` 环境，再输入 **YES**。助手会在内存中生成临时的加密 P12，通过 GitHub CLI 的标准输入写入三个环境 Secrets。它们是 IOS_P12_B64、IOS_P12_PASSWORD、IOS_PROFILE_B64。此步会更新同名项，不需要自己复制内容。若只写入一部分，请完整重试步骤 2。[GitHub CLI 说明](https://cli.github.com/manual/gh_secret_set)

## 5 · 先只签名和验证

在 Windows 的拾帧仓库目录打开 PowerShell。先执行第一行，必须显示当前分支为 ios/iphone-preview，且没有待提交的改动。若显示其他分支或文件，先停下，不要覆盖或提交其他人的改动。确认后逐行执行剩余命令。

```powershell
git status -sb
git pull --ff-only origin ios/iphone-preview
git commit --allow-empty -m "[testflight-check]"
git push origin HEAD:ios/iphone-preview
```

打开 [TestFlight 构建任务](https://github.com/AlexanderGZW/Shizhen/actions/workflows/testflight.yml)，也可从 [全部 Actions](https://github.com/AlexanderGZW/Shizhen/actions) 进入。点开最新的对应提交，核对工作流、脚本、项目代码及提交作者，确认可信后选择 Review deployments → testflight → Approve and deploy。切勿批准陌生提交。

**通过标志**为签名和检查步骤绿色，上传步骤跳过。此时不会向 Apple 发送 IPA，手机还收不到邀请。若待审批的记录没有出现，请确认推送分支、提交信息、Actions 开关和环境配置。GitHub 的 Run workflow 按钮需要工作流已在默认分支上，本方案在独立分支使用精确的提交信息触发。[GitHub 触发机制](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows#workflow_dispatch)

## 6 · 授权内测上传

1. 账户持有人打开 [App Store Connect → 用户和访问](https://appstoreconnect.apple.com/access/users)，选择「集成 → App Store Connect API」。如未开通，先按页面申请 API 访问权，等批准。
2. 在 **团队密钥** 创建专用密钥，名称如 Shizhen TestFlight，访问职能选「开发者」。团队密钥可作用于该团队的全部应用，请核对范围。如果是共享组织，先征得组织授权。此流程使用团队密钥，不能用 APNs 推送密钥或个人密钥替代。
3. 记下 Key ID 和 Issuer ID，保存只可下载一次的 AuthKey_XXXXXXXXXX.p8，做好加密备份。Issuer ID 与十位的 Team ID 不同。[Apple API 密钥指南](https://developer.apple.com/cn/help/app-store-connect/get-started/app-store-connect-api/)
4. 打开 AppleSetup.exe 选 **3**，选择原始 .p8，按提示输入 Issuer ID。助手从文件名读取 Key ID，确认目标再输入 **YES**。这将配置 ASC_KEY_B64、ASC_KEY_ID、ASC_ISSUER_ID。确认环境中共有六项 Secrets。
5. 在同一干净分支中执行以下命令，仍需核对并批准本次 GitHub 环境部署。只有本次明确选择上传，才会向 Apple 提交安装包。

```powershell
git status -sb
git commit --allow-empty -m "[testflight-upload]"
git push origin HEAD:ios/iphone-preview
```

工作流使用 GitHub 托管的 macOS 机器，自动分配构建号、临时导入签名、构建真机 IPA、验证签名和 App ID，再通过 Apple 工具上传。不会把证书、私钥或真机 IPA 发布为公共构建附件。GitHub Actions 的可用性及计费以仓库设置为准。

## 7 · iPhone 收到邀请并安装

1. GitHub 显示上传成功后，去 App Store Connect → 我的 App → 拾帧 → TestFlight，等待 Apple 处理构建。上传成功与可安装是两个状态。[Apple 上传说明](https://developer.apple.com/cn/help/app-store-connect/manage-builds/upload-builds/)
2. 如显示缺少合规信息，请按实际实现填写。此版本使用 TLS 连接和 SHA-256 校验，工程未替你假定出口合规豁免。务必查看 Apple 的处理邮件和页面提示。
3. 在「内部测试」旁点加号，创建「自己测试」群组，启用自动分发，将有应用访问权的自己添加为内部测试员，并核对当前构建是否已加入。需要时手动添加首个构建。后续通过处理且符合条件的版本可自动送达群组。[内部测试员指南](https://developer.apple.com/cn/help/app-store-connect/test-a-beta-version/add-internal-testers/)
4. 在 iPhone 打开邀请邮件，通过 TestFlight 接受邀请并安装。先用有独立备份的 JPG 和 HEIC，在同一 Wi-Fi 下和 Windows v0.9.3 测试双向传输、暂停、重新选择与重复恢复。未通过真机测试前保留所有原片。

## 遇到问题

- **没有看到团队密钥**。确认付费资格、账户持有人权限和 API 访问申请状态。
- **签名证书找不到或描述文件无效**。核对证书类型、有效期、精确 App ID、团队和生成 CSR 的 Windows 用户。更换证书后重新生成描述文件，并重跑助手第 2 项。
- **构建环境版本不匹配**。工程固定 .NET SDK 10.0.202 和 Xcode 26.3。若托管机器更新，需一起核对 [官方版本组合](https://github.com/dotnet/macios/releases/tag/dotnet-10.0.1xx-xcode26.2-10233)。
- **上传失败**。先查 Apple 是否已收到同一版本，避免盲目重复上传。核对密钥类型、Key ID、Issuer ID、角色和 App 记录。
- **安全提示**。如发现密钥泄露，请到 Apple 平台撤销相应密钥，并替换环境 Secrets。排查问题只需分享已脱敏的错误摘要和失败步骤，切勿发送凭证文件。
