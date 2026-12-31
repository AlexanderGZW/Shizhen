# 拾帧 v0.9.4 · 临时团队 TestFlight 内测

**停用旧版操作指南和旧签名助手。** 适用于已获团队授权的付费开发者。你只需 Windows 和 iPhone。无需重复付费。此流程不会提交 App Store 正式上架审核。

| 只供 Beta 使用 | 固定值 |
|---|---|
| 临时精确 Bundle ID | `app.shizhen.lan.beta` |
| App Store Connect 名称（示例） | 拾帧实验室 Beta |
| 手机桌面 | 拾帧 Beta，黄色 BETA 标志 |
| SKU（示例） | `SHIZHEN-BETA-094` |
| GitHub 环境 | `testflight-beta` |
| Git 分支 | `ios/iphone-preview` |

## 1 · 选对临时团队

登录 [Apple Developer](https://developer.apple.com/account/)，选择已授权你内测的团队，从会员信息中记下 10 位 Team ID。在 [App Store Connect](https://appstoreconnect.apple.com/) 再确认团队一致。若只有内测邀请，证书及描述文件由账户持有人或管理员处理。请使用自己的受邀身份，不要互换账号密码或双重认证验证码。不要把任何凭证、证书或描述文件放入仓库、聊天或截图。

**不要在临时团队注册正式名「拾帧」或正式 ID `app.shizhen.lan.ios`。** 若以前已用旧指南创建过该记录，停止给它上传，不要自行删除或撤销团队其他证书。在长期团队正式注册前，先核对标识和名称可用性。仅内测的应用不能直接依赖转让来完成商用迁移。[Apple 转让条件](https://developer.apple.com/cn/help/app-store-connect/transfer-an-app/app-transfer-criteria/)

## 2 · 在电脑创建应用记录

1. 打开 [Identifiers](https://developer.apple.com/account/resources/identifiers/list)，点加号，选择 App IDs → App。Description 可以填 Shizhen Beta，选择 Explicit，Bundle ID 填 `app.shizhen.lan.beta`。暂时保持能力默认值。核对后注册。[官方说明](https://developer.apple.com/cn/help/account/identifiers/register-an-app-id/)
2. 若 ID 已经属于该团队，可核对后复用。若其他团队已占用，请先停止，统一更新 Beta 标识、签名助手、应用启动校验、测试和工作流。不要改用商用 ID 或通配符。
3. 打开 [我的 App](https://appstoreconnect.apple.com/apps)，点加号 → 新建 App。平台选 iOS，名称可用「拾帧实验室 Beta」或其他独立测试名，主要语言选简体中文，选择上一步的套装 ID，SKU 可用 `SHIZHEN-BETA-094`。确认后创建。[官方说明](https://developer.apple.com/cn/help/app-store-connect/create-an-app-record/add-a-new-app/)

## 3 · Windows 创建证书和描述文件

1. 解压 v0.9.4 Beta Windows 助手压缩包到专用目录，保留 EXE 旁的 DLL 和 JSON。若从源码构建，请在仓库根目录使用 .NET 8 SDK 执行 `dotnet run --project tools/AppleSetup`。助手为未签名内测工具，只运行你核对过的版本。
2. 打开 AppleSetup.exe，确认标题包含 Beta 0.9.4，输入 **1**，按提示输入开发者联系邮箱。它在当前 Windows 用户的密钥存储中创建或复用 RSA 签名密钥，并在 `%LOCALAPPDATA%\ShizhenSigning\Beta` 生成 CSR 文件。请保留这个 Windows 用户配置，不要重装后再找私钥。
3. 到 [Certificates](https://developer.apple.com/account/resources/certificates/list)，点加号，选择 **Apple Distribution**，上传刚刚选中的 .certSigningRequest，下载签发的 .cer。别选开发证书。如果提示证书名额已满，请先核对团队现有用途，不要直接撤销旧证书。
4. 到 [Profiles](https://developer.apple.com/account/resources/profiles/list)，点加号，在 Distribution 里选择 **App Store Connect**，选择上面的精确 App ID 和刚创建的分发证书，名称如 Shizhen Beta TestFlight，生成并下载 .mobileprovision。无需填写 iPhone UDID。[官方说明](https://developer.apple.com/cn/help/account/provisioning-profiles/create-an-app-store-provisioning-profile/)
5. 将下载的材料保存在仓库外的受保护目录。签名助手绑定生成请求时的本机 Windows 用户。若要迁移电脑，应提前妥善备份签名身份或安排重新签发。

## 4 · 在 GitHub 建立受保护的 testflight-beta 环境

1. 登录有仓库管理权限的 GitHub 账号。进入 [Settings → Environments](https://github.com/AlexanderGZW/Shizhen/settings/environments)，新建名为 `testflight-beta` 的环境。
2. 在 Deployment branches and tags 选择 **Selected branches and tags**，只添加一条 Branch 规则 `ios/iphone-preview`。不要添加通配符或标签。
3. 启用 **Required reviewers**，添加你自己或可信维护者。独自管理时保留允许自己审批，否则请另一位指定审核人审批。保存规则。公开仓库的助手会先检查这两项配置，再允许写入密钥。[GitHub 环境保护说明](https://docs.github.com/en/actions/how-tos/deploy/configure-and-manage-deployments/manage-environments)
4. 在 Windows 安装官方 [GitHub CLI](https://cli.github.com/) 的默认 x64 版本。也可以在 PowerShell 执行以下第一行。安装完成后重新打开 PowerShell 再执行后两行，通过浏览器登录 GitHub。电脑已配置 SSH 时无需覆盖现有 SSH 密钥。

```powershell
winget install --id GitHub.cli -e
gh auth login --hostname github.com --git-protocol ssh --skip-ssh-key --web
gh auth status
```

5. 再次打开 AppleSetup.exe 选 **2**，依次选 .cer 和 .mobileprovision，再输入临时团队的 Team ID。核对目标必须是 `AlexanderGZW/Shizhen` 的 `testflight-beta` 环境，再输入 **YES**。助手会在内存中生成临时的加密 P12，通过 GitHub CLI 的标准输入写入四个环境 Secrets。它们是 BETA_TEAM_ID、BETA_IOS_P12_B64、BETA_IOS_P12_PASSWORD、BETA_IOS_PROFILE_B64。此步会更新同名项，不需要自己复制内容。若只写入一部分，请完整重试步骤 2。[GitHub CLI 说明](https://cli.github.com/manual/gh_secret_set)

## 5 · 先只签名和验证

在 Windows 的拾帧仓库目录打开 PowerShell。请使用本分支最新版本，旧版通用 Secrets 和触发命令已停用。先执行第一行，必须显示当前分支为 ios/iphone-preview，且没有待提交的改动。若显示其他分支或文件，先停下，不要覆盖或提交其他人的改动。确认后逐行执行剩余命令。

```powershell
git status -sb
git pull --ff-only origin ios/iphone-preview
git commit --allow-empty -m "[beta-check]"
git push origin HEAD:ios/iphone-preview
```

打开 [TestFlight 构建任务](https://github.com/AlexanderGZW/Shizhen/actions/workflows/testflight.yml)，也可从 [全部 Actions](https://github.com/AlexanderGZW/Shizhen/actions) 进入。点开最新的对应提交，核对工作流、脚本、项目代码及提交作者，确认可信后选择 Review deployments → testflight-beta → Approve and deploy。切勿批准陌生提交。

**通过标志**为签名和检查步骤绿色，上传步骤跳过。此时不会向 Apple 发送 IPA，手机还收不到邀请。若待审批的记录没有出现，请确认推送分支、提交信息、Actions 开关和环境配置。GitHub 的 Run workflow 按钮需要工作流已在默认分支上，本方案在独立分支使用精确的提交信息触发。[GitHub 触发机制](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows#workflow_dispatch)

## 6 · 授权内测上传

1. 账户持有人打开 [App Store Connect → 用户和访问](https://appstoreconnect.apple.com/access/users)，选择「集成 → App Store Connect API」。如未开通，先按页面申请 API 访问权，等批准。
2. 在 **团队密钥** 创建专用密钥，名称如 Shizhen Beta TestFlight，访问职能选「开发者」。团队密钥可作用于该团队的全部应用，请核对范围。如果是共享组织，先征得组织授权。此流程使用团队密钥，不能用 APNs 推送密钥或个人密钥替代。
3. 记下 Key ID 和 Issuer ID，保存只可下载一次的 AuthKey_XXXXXXXXXX.p8，做好加密备份。Issuer ID 与十位的 Team ID 不同。[Apple API 密钥指南](https://developer.apple.com/cn/help/app-store-connect/get-started/app-store-connect-api/)
4. 打开 AppleSetup.exe 选 **3**，选择原始 .p8，按提示输入 Issuer ID。助手从文件名读取 Key ID，确认目标再输入 **YES**。这将配置 BETA_ASC_KEY_B64、BETA_ASC_KEY_ID、BETA_ASC_ISSUER_ID。确认环境中共有七项 Secrets。
5. 在同一干净分支中执行以下命令，仍需核对并批准本次 GitHub 环境部署。只有本次明确选择上传，才会向 Apple 提交安装包。

```powershell
git status -sb
git commit --allow-empty -m "[beta-upload]"
git push origin HEAD:ios/iphone-preview
```

工作流使用 GitHub 托管的 macOS 机器，自动分配构建号、临时导入签名、构建真机 IPA、验证签名和 App ID，再通过 Apple 工具上传。不会把证书、私钥或真机 IPA 发布为公共构建附件。GitHub Actions 的可用性及计费以仓库设置为准。

## 7 · iPhone 收到邀请并安装

1. GitHub 显示上传成功后，去 App Store Connect → 我的 App → 拾帧实验室 Beta → TestFlight，等待 Apple 处理构建。上传成功与可安装是两个状态。[Apple 上传说明](https://developer.apple.com/cn/help/app-store-connect/manage-builds/upload-builds/)
2. 如显示缺少合规信息，请按实际实现填写。此版本使用 TLS 连接和 SHA-256 校验，工程未替你假定出口合规豁免。务必查看 Apple 的处理邮件和页面提示。
3. 在「内部测试」旁点加号，创建「自己测试」群组，启用自动分发，将有应用访问权的自己添加为内部测试员，并核对当前构建是否已加入。需要时手动添加首个构建。后续通过处理且符合条件的版本可自动送达群组。[内部测试员指南](https://developer.apple.com/cn/help/app-store-connect/test-a-beta-version/add-internal-testers/)
4. 在 iPhone 打开邀请邮件，通过 TestFlight 接受邀请并安装。先用有独立备份的 JPG 和 HEIC，在同一 Wi-Fi 下和 Windows v0.9.3 测试双向传输、暂停、重新选择与重复恢复。未通过真机测试前保留所有原片。

<a id="exit-beta"></a>
## 8 · 在测试过期或账号收回前迁移原片

1. 回到拾帧 Beta 首页，点「导出恢复原片」。在系统文件选择器中选应用容器以外的可信目录，例如「我的 iPhone」下自己建立的独立目录，或外接存储。不要选「拾帧 Beta」自己的文件夹。若不希望照片传到云端，请勿选择云盘。导出内容是明文原片，可能保留拍摄地点。
2. 核对导出数量，保留生成的整个 Shizhen 文件夹和里面的 Shizhen-v1.tsv。只迁移恢复目录当前层中支持的完整图片，单张最多 200 MiB，单次最多 5 万张。仅存在于手机系统照片图库的内容无需迁移。若 App 已过期，可先在系统「文件」中尝试另存恢复目录，电脑上的源文件仍应保留。
3. 在另一版本首页点「导入迁移目录」，选上一步生成的 Shizhen 文件夹。导入验证每张图片，相同内容跳过，同名不同内容编号保留。意外中断后可重新导入。核对数量和照片后再卸载旧版，换版本后需重新连接电脑。
4. 账号退出时，在 GitHub 中移除 Beta 环境里的临时 Secrets，并由团队持有人撤销此次专用 API 密钥。不要撤销其他项目正在使用的证书。未来正式应用通过长期团队单独注册和配置。

## 遇到问题

- **没有看到团队密钥**。确认付费资格、账户持有人权限和 API 访问申请状态。
- **签名证书找不到或描述文件无效**。核对证书类型、有效期、精确 App ID、团队和生成 CSR 的 Windows 用户。更换证书后重新生成描述文件，并重跑助手第 2 项。
- **构建环境版本不匹配**。工程固定 .NET SDK 10.0.202 和 Xcode 26.3。若托管机器更新，需一起核对 [官方版本组合](https://github.com/dotnet/macios/releases/tag/dotnet-10.0.1xx-xcode26.2-10233)。
- **上传失败**。先查 Apple 是否已收到同一版本，避免盲目重复上传。核对密钥类型、Key ID、Issuer ID、角色和 App 记录。
- **安全提示**。如发现密钥泄露，请到 Apple 平台撤销相应密钥，并替换环境 Secrets。排查问题只需分享已脱敏的错误摘要和失败步骤，切勿发送凭证文件。
