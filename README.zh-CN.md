<img src="docs/icon.png" width="96" align="left" hspace="12" vspace="4">

# Serendipity

**中文 · [English](README.md)**

一个**纯本地、零联网、零依赖**的 Android 图库:打开就是相册墙,按相册看图看视频,
能移动、复制、删除、裁剪、粗剪视频,还能按**文件内容哈希**把同一张照片找出来。

**纯 Java + 系统控件手写,零第三方依赖**(没有 AndroidX / Compose / Kotlin / Glide / ExoPlayer),
不用 Gradle、不用 Android Studio —— 一个 `build.sh` 走完 `aapt2 → javac → d8 → apksigner`,
APK 约 **210 KB**。

---

## 当前版本

| 版本 | versionCode | 说明 |
|---|---|---|
| **1.0** | 100 | 稳定版,推荐安装 |
| **1.0-beta** | 99 | 1.0 之前的快照(没有整理模式 / 大图页删除),留作对照 |

> 版本号在 2026-12-29 **重新编号**:内部迭代到 5.0.4 之后,对外发布统一从 **1.0** 开始。
> 早期 1.x–4.x 属于内部试验,不发布、不提供下载(记录保留在 [CHANGELOG.md](CHANGELOG.md))。
> 映射关系:`5.0.4 → 1.0`、`4.6 → 1.0-beta`。

安装:见 [Releases](../../releases)。包名 `com.serendipity.gallery`,签名固定,
**1.0-beta 可以直接升级到 1.0,不用卸载**。

---

## 特点

**看图**

- 相册墙 → 相册内网格,两级就到底,没有时间轴、没有"发现"页
- 双指捏合改列数(外滑变小 / 聚拢变大),默认**每行 2 张**
- 缩略图磁盘缓存 + 内存缓存,滑多快都不掉帧;滚动条只有一条轨道和滑块,不带日期气泡
- **相同内容**:大图页底部「相同」或相册网格长按 →「相同内容」,按**文件大小预筛 + 整份 SHA-256**
  把同一张照片全部聚到一起;结果一行一张,标出**所在文件夹**,点文件夹能跳到那个相册并**定位到那一张**
- **相似**:相册头部「相似」开关,只看**本相册内**内容一致的文件,结果**按哈希值排**,同一份内容必相邻

**看视频**

- 翻到就播,播完回封面;左右划翻页;控制器点一下才出来
- 循环 / 重力感应转向 / **A-B 循环**(原地 seek,不切片段)/ 双指放大到 500%

**管理**

- 移动 / 复制(只用 App 内相册选择器,不跳系统文件树)、重命名、修改拍摄日期
- 删除:**大图页底部「删除」**(回收站 / 彻底删除 / 取消,删完自动翻下一张,视频也支持);
  网格里长按可多选批量删
- 回收站(Android 11+ 系统回收站,可恢复)
- Like 与「只看 Like」、设为壁纸、设置相册封面、隐藏相册(不动磁盘文件)
- **整理模式**:相册首页 ⋯ →「整理模式」,长按卡片拖动排序,拖到屏幕上下边缘自动连续滚动,
  **按返回即确认**,退出后长按相册照常弹菜单
- 相册内排序:相册页头部「排序」(只影响当前相册);主界面 ⋯ →「排序方式」统一批量
- 重复照片(全库扫描,索引缓存,第二次扫描一两秒)+ 一键去重(两步确认,每组至少留一张)

**兜底**

- 崩溃时把堆栈直接显示在界面上(`CrashActivity`),而不是静默退出

---

## 隐私

- **没有申请 `INTERNET` 权限** —— 从系统层面就不可能有任何上传
- 所有数据只在本机;缩略图缓存和哈希索引用 App 私有目录,存储页可以一键清理
- 不收集任何统计、不做任何追踪

---

## 系统要求

- Android 7.0(API 24)及以上,`targetSdk 34`
- 回收站需要 Android 11+
- 重命名 / 改拍摄日期需要 Android 11+ 的写入授权
- 格式取决于系统解码器:WebP 全版本原生支持,HEIF 需 API 28+,AVIF 需 API 31+

---

## 从源码构建

只需要 **JDK 11** 和 **Android SDK**(build-tools 34.0.0 + platform android-34),不需要 Gradle:

```bash
export JAVA_HOME=/path/to/jdk-11
export ANDROID_HOME=/path/to/android-sdk     # 需要 build-tools/34.0.0 和 platforms/android-34
./build.sh                                    # 产物: build/Serendipity-1.0.apk
```

签名默认会自动生成一个**仅本地调试用**的 keystore(`keystore/debug.keystore`,**不进仓库**)。
要换成自己的正式签名:

```bash
export SERENDIPITY_KS=/path/to/my.keystore
export SERENDIPITY_KS_PASS=******
export SERENDIPITY_KS_ALIAS=myalias
./build.sh
```

> ⚠️ **签名一旦换了,已安装的旧版本就无法覆盖升级**,只能卸载重装。请长期保存同一份 keystore。

---

## 版本号约定

`versionCode = 主版本 × 100 + 次版本 × 10 + 修订`:

| 版本名 | versionCode |
|---|---|
| 1.0-beta | 99 |
| **1.0** | **100** |
| 1.0.1 | 101 |
| 1.1 | 110 |
| 2.0 | 200 |

改版本号只需改 `build.sh` 里的 `--version-code` 和 `--version-name` 两行(以及产物文件名)。

---

## 项目结构

```
app/
  AndroidManifest.xml
  res/                          资源(少量图标 + 主题;界面全部代码绘制)
  java/com/serendipity/gallery/
    AlbumListActivity.java      相册墙(整理模式 / 隐藏 / 分享 / 封面)
    PhotoGridActivity.java      相册内网格(多选、长按菜单、只看 Like、相似开关、相册内排序)
    ViewerActivity.java         大图 + 视频(手势翻页、自绘控制器、A-B 循环、删除)
    DuplicatesActivity.java     重复照片 / 相同内容结果页(一行一张,可核验、可去重)
    DupScan.java                内容哈希比对(大小预筛 + SHA-256 + 索引缓存)
    EditActivity.java           裁剪 / 2K·4K 导出
    VideoTrimActivity.java      视频粗剪(不改关键帧、画质零损失)
    StorageActivity.java        存储与缓存统计
    ImageStore.java             MediaStore 索引(单例 + 监听,全应用只查一次)
    ThumbLoader / ThumbDisk     缩略图解码 + 内存/磁盘缓存
    GridCellView / RoundedThumbView / ZoomImageView / PhotoPagerView / CropView / FastBar / PinchGridView
    MediaOps.java               删除 / 移动 / 复制 / 回收站 / 保存副本
    Sorter.java Prefs.java Ui.java Decoder.java Perm.java ...
build.sh                        全部构建流程(aapt2 → javac → d8 → zipalign → apksigner)
tools/                          图标生成、APK 归档脚本
docs/                           早期规格、格式说明、网盘调研、版本历史
.github/workflows/build.yml     推送到 main 时自动构建 APK(不签名进仓库,只上传 artifact)
```

---

## 设计取舍(重要)

这是一个**自用**项目,很多决定是"怎么顺手怎么来",不是"怎么通用怎么来":

- 崩溃时把堆栈直接显示在界面上,而不是静默退出 —— 自用排查快得多
- 相册长按菜单里**故意没有"删除相册"**(太容易误操作)
- 视频翻到就自动播,不省电、不考虑流量
- 拒绝任何依赖库:宁可自己写播放控制器、自己算布局
- 相册列表**只能手动整理排序**(⋯ → 整理模式),没有按日期/名称排

---

## 已知限制

1. **逐张删除需要确认一次**(我们自己的框 + 系统回收站确认)。
   试过三条"零确认删除"的路线,全部被 Android 拦住:系统回收站只允许带确认的
   `createTrashRequest`;第三方改 `IS_TRASHED` 会被 MediaProvider 拒绝;
   自建回收站又需要「所有文件访问」,而该权限在部分国产 ROM 上实际不生效。
2. **相册列表不再支持日期/名称排序**,顺序 = 整理模式拖出来的那份;整理过之后新相册排到末尾。
3. **「相似」在「全部照片」里等于全库比对**,第一次会慢(同大小才能触发哈希,一般还好)。
4. 视频播放用系统 `MediaPlayer` + `TextureView`,没有逐帧步进;A-B 的精度是"毫秒定位 + SEEK_CLOSEST"
5. 「修改拍摄日期」改的是 MediaStore 里的值(影响排序和其它应用看到的日期),**不重写文件内部 EXIF 字节**
6. 整个相册一次分享最多 100 项(系统对 Intent 大小有限制)
7. 没有任何联网 / 网盘功能(调研见 [docs/cloud-research.md](docs/cloud-research.md))

---

## 不打算做的(以及原因)

- **多语言 / 英文界面**:界面文字全部硬编码在 Java 里(约 452 条),做成资源 + 翻译是一次性 1~2 天的重活,
  而且每加功能都要翻译两遍。项目定位是自用,所以**不做**。想要英文界面的,欢迎 fork 自己改。
- 云同步 / 网盘、AI 图像分类、人脸识别、地图相册、滤镜拼图、视频壁纸、图片旋转写入 —— 都不在路线图里。
- 图片来源识别(AI 生成标记):只做得到"声明式元数据"(C2PA / XMP / PNG 参数),截图转发就会丢,
  给了结论反而误导,所以不给。

## 名称说明

`Serendipity` 是普通英文单词(意外发现美好事物的能力)。同名作品有 2001 年的电影和纽约的餐厅,
但都属于完全不同的类别;作为软件名属于"字典词"用法,商标排他性较弱。
个人项目 / 自用没问题,要商用请自行做商标检索。

## 图标

图标是代码画出来的(`tools/make_icon.py`,Pillow):渐变底 + 两张交叠的照片 + 一颗四角星。

```bash
python3 tools/make_icon.py     # 重新生成 mipmap-* 全部尺寸 + docs/icon.png
```

## License

[MIT](LICENSE)
