# FoxPlay-plugins（开源免签名直装插件库）

**FoxPlay** 移动端全量开源扩展插件仓库（遵循 [AGPL-3.0](LICENSE) 开源协议与**壳源分离**架构：所有插件均不内置任何第三方盗版或平台站点地址，外部源由用户自行导入）。

本仓库所有插件均为 **纯明文 `.zip` 免签名直装格式**——无需官方私钥签发、无需 `.koreplugin` 加密封装，编译产出的 `.zip` 包即可在 FoxPlay 中直接安装加载。

---

## 已开源插件清单（共 12 款）

| 插件 ID | 名称 | 版本 | 功能说明 |
| --- | --- | --- | --- |
| `demo` | **计算器 Demo** | `1.0.0` | 独立扩展示例：表达式计算、状态管理与结果弹窗 |
| `douyin` | **抖音刷视频** | `1.0.0` | 可插拔沉浸式上下滑刷视频扩展，严格遵循壳源分离，支持导入抖音等短视频源、多槽位双向预加载、热榜与搜索、评论楼中楼、作者主页、无水印保存与账号 Cookie 登录 |
| `emby` | **Emby / Jellyfin** | `1.0.0` | Emby 与 Jellyfin 私有媒体库客户端：支持多服务器切换、Quick Connect 登录、原画直连与转码播放、外挂字幕、继续观看及播放进度双向同步 |
| `livecast` | **聚合直播** | `1.0.0` | 多平台可插拔互动直播模块，支持 JS/JSON/M3U 直播源、多清晰度多线路切换、逐帧实时弹幕与悬浮小窗 |
| `manga` | **漫画** | `1.0.0` | 多源聚合高清漫画阅读器：遵循壳源分离，兼容阅读3.0(Legado)图源、自定义JS图源、Komga/Kavita/OPDS私有漫库及本地CBZ/ZIP/EPUB导入，支持条漫连读与日漫翻页 |
| `mpv` | **MPV 播放内核** | `1.0.0` | 内置 libmpv + libplacebo (gpu-next) + libass 全能播放内核，支持杜比视界/HDR色调映射、硬解与 ASS 特效字幕。 |
| `music` | **音乐** | `1.0.0` | 多源聚合音乐与后台听歌：支持网易云/QQ音乐官方账号登录、Navidrome私有云及自定义JS/JSON音源脚本换源 |
| `nodeprojects` | **Node.js 项目管理器** | `1.0.0` | 导入本地 Node.js 项目，安装 npm 依赖，独立启动、停止和查看实时日志 |
| `novel` | **小说** | `1.0.0` | 多源聚合小说阅读器与后台听书：兼容开源阅读(Legado 3.0)书源、自定义JS书源、OPDS私有书库、TVBox书源及本地TXT/EPUB导入，支持六维无极排版与一键换源 |
| `ssh` | **SSH 管理** | `1.0.0` | 管理多台 SSH 主机、使用交互终端、监控系统资源、浏览和传输文件、编辑代码及管理 Docker 容器。 |
| `webpages` | **网页** | `1.0.0` | 从底部导航浏览网页，支持媒体资源、搜索与播放。 |
| `zhuiju` | **追剧** | `1.0.0` | 追剧推荐、追更周历、详情页追更与剧评、高级配置 |

---

## 三种免签名直装方式

### 方式一：插件市场一键订阅（推荐）
打开 **FoxPlay** → **设置 → 插件管理 → 浏览插件市场 → 添加 JSON 市场源**，填入以下任一地址即可在线浏览并一键免签直装所有 `.zip` 插件：

```text
https://raw.githubusercontent.com/afox12/FoxPlay-plugins/main/market/catalog.json
```

### 方式二：直链安装
复制 `market/packages/<id>/1.0.0/<abi>/<id>-<abi>-v1.0.0.zip`（或 Releases 页面附件）的 `.zip` 直链，在 **插件管理 → 直链安装** 中粘贴即可直接下载安装。

### 方式三：本地 `.zip` 文件导入
下载对应架构（64 位手机选 `arm64-v8a`，32 位选 `armeabi-v7a`）的 `.zip` 插件包到手机本地，在 **插件管理 → 本地导入** 中选择该 `.zip` 文件即可免签安装，重启应用生效。

---

## 自行开发与本地免签打包

本仓库自带与宿主匹配的编译期 API 快照（`sdk/`）与独立 Gradle 构建脚本，无需宿主源码或任何签名证书即可独立编译生成可直装的 `.zip` 插件包：

```bash
# 需要 JDK 21 与 Android SDK Platform 37 (ANDROID_HOME)
# 编译并打包全部免签直装 .zip 插件：
./gradlew assemble

# 单独打包某一款插件（例如抖音刷视频扩展）：
./gradlew :plugins:douyin:preparePlugin
```

打包产物位于 `plugins/<id>/build/distribution/<id>-<abi>-v<version>.zip`，可直接导入 FoxPlay 安装运行。

新建自定义插件可使用脚手架命令：

```bash
./gradlew newPlugin -Pid=myplugin -Ptitle="我的扩展"
```
