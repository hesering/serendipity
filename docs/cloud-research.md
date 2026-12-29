# PureView 接入网盘 · 可行性排查（2026-12 调研）

> 结论先放前面：**能做**。但不同网盘难度差很多，建议路线是
> **WebDAV 通用（一步覆盖坚果云/NAS/Alist）→ OneDrive / Dropbox → 最后才考虑 Google Drive**。
> 阿里云盘、百度网盘直连不建议做。

## 一、先说 PureView 这边的成本

| 项 | 说明 |
|---|---|
| 权限 | 需要加 `INTERNET`（现在完全没有网络权限，这也是"不联网"这个卖点的底气） |
| 依赖 | **不用加库**。`HttpURLConnection` + 系统自带 `org.json` 足够 |
| 登录 | 要么「服务器地址 + 账号 + 应用密码」（WebDAV），要么浏览器 OAuth 跳回 App（OneDrive/Dropbox/Drive） |
| 缩略图 | 必须自己做**磁盘缓存**（网盘没有本地 MediaStore 的缩略图）。这是工作量的大头 |
| 视频 | `VideoView` 可以直接播 https 地址，前提是服务器支持 Range 请求（WebDAV 基本都支持） |
| 图片解码 | 走现有的 `Decoder`，但输入源从 `content://` 换成 `https://`，要包一层下载到临时文件的逻辑 |

粗略工作量：**只读浏览（列表 + 缩略图 + 大图 + 视频）≈ 1500～2000 行**；
再支持上传 / 移动 / 删除，再加一倍。

## 二、各网盘可行性

### ✅ A. 通用 WebDAV —— 最优先
| 网盘 | WebDAV | 免费 | 说明 |
|---|---|---|---|
| **坚果云** | 原生，全平台 | ✅ | `https://dav.jianguoyun.com/dav/`，用「应用密码」登录，国内速度快，15 年老厂，最稳 |
| **123 云盘** | 原生 | ⚠️ | 免费用户每月下载流量 10GB、视频 480P 限制 |
| **Nextcloud / 群晖 NAS / 极空间** | 原生 | ✅ | 自建，最可控 |
| **Alist（自建）** | 原生 | ✅ | **关键**：Alist 可以把阿里云盘 / 百度网盘 / 夸克 / 115 都挂成 WebDAV |
| 阿里云盘 | ⚠️ 官方 WebDAV 需「三方应用权益包」 | 💰 | 6.0 起把 WebDAV、三方高速下载打包成付费权益（首发 10 元/月） |

- 优点：一个实现打通全部；认证简单（Basic Auth）；只依赖标准 HTTP
- 缺点：坚果云免费版有流量限制；WebDAV 列目录（PROPFIND）在大目录下偏慢，需要分页/缓存

### ✅ B. OneDrive（微软）
- Graph API + OAuth2（PKCE），**自定义 URI scheme 在微软这边是支持的**，sideload 也能用
- 个人微软账号即可，注册应用免费，不需要审核（个人自用）
- 支持缩略图接口（`/thumbnails`），**不用自己下原图**，这点比 WebDAV 舒服
- 支持 Range，可以直接播视频

### ✅ C. Dropbox
- OAuth2 + PKCE，自定义 scheme 可用；开发模式应用限 500 用户，自己用完全够
- 有缩略图接口；支持临时直链

### ⚠️ D. Google Drive —— 能做但最麻烦
- 2026 年的现状：**新建的 Android 类型 OAuth 客户端默认关闭自定义 URI scheme**，
  官方文档也写明 Android 不再支持自定义 scheme；loopback（127.0.0.1）自 2022 年起对 Android 关闭
- 官方现在推的是 **Google Identity Services `AuthorizationClient`**，但那需要
  `play-services-auth`（依赖库），跟"零依赖手搓编译"冲突
- 还残留一条路：在 Cloud Console 的 OAuth 客户端「高级设置」里手动勾选
  *Enable Custom URI scheme* —— 能用，但属于 Google 自己标"不推荐、将被移除"的路径
- 另外 `drive.readonly` 是敏感权限，公开分发要过验证；自用可以把自己加成 test user
  （但 Testing 状态下 `drive.file` 的 refresh token 只有 7 天有效期）

### ❌ E. 阿里云盘（直连）
- 有开放平台，但第三方客户端能力被收进付费「三方应用权益包」
- 社区里的第三方客户端大多是逆向接口，随时可能失效，且违反服务条款
- **建议**：想接阿里云盘 → 走 Alist + WebDAV

### ❌ F. 百度网盘（直连）
- 有开放平台，但授权后基本只能访问 **应用自己的目录**（`/apps/xxx`），
  看不到用户自己的整个网盘 —— 对"看图库"没有意义
- 无 WebDAV。**建议**：同样走 Alist

### 其它
- **S3 / OSS / R2（对象存储）**：可行，但要自己实现 SigV4 签名，工作量大且对看图场景收益小
- **SMB / SFTP（局域网 NAS 直连）**：体验最好（局域网快），但需要第三方库（jcifs-ng / sshd），
  **违反零依赖**；如果哪天真要做，我建议单独讨论要不要放弃零依赖

## 三、如果做，我的建议路线

1. **第一阶段：WebDAV 只读**
   - 设置页填：服务器地址 / 账号 / 应用密码
   - 首页多一个"网盘"卡片 → 进目录浏览 → 点图看大图、点视频直接播
   - 缩略图懒加载 + 磁盘 LRU 缓存
   - 价值最高、依赖最少，坚果云和 NAS 用户立刻能用
2. **第二阶段：OneDrive / Dropbox**
   - 加 OAuth（浏览器跳转 + `pureview://oauth` 回调）
   - 用它们的缩略图接口，省掉自建缓存的一部分
3. **第三阶段（可选）：Google Drive**
   - 要么接受 `play-services-auth` 依赖，要么走"高级设置勾自定义 scheme"这条不推荐的路
4. **阿里云盘 / 百度网盘**：不做直连，让用户用 Alist 转成 WebDAV

## 四、需要你先确认的

1. **你实际用哪个网盘？** 如果主要是坚果云 / NAS / Alist，那第一阶段就够，完全不用碰 OAuth
2. **能接受加 `INTERNET` 权限吗？**（现在这版是真·零联网）
3. 需求是**只读**（看图/看视频）还是也要**上传/备份**？只读的话工作量小一半
