# Nightmare Road-ET Server 1.9.1

本地 AI 绘图服务端（Windows / Linux x86_64 / macOS 启动器），由 C 外壳 + stable-diffusion.cpp `sd-server` CPU 引擎 + Python 管理端组成。

## 1.9.1 修复重点
- **中文乱码**：Windows 控制台同时设置输入/输出 UTF-8 代码页，字体按“微软雅黑 → 微软雅黑 UI → 新宋体 → 宋体”回退，不再写死缺失的 `Microsoft YaHei Mono`；exe 内嵌 `activeCodePage=UTF-8` 清单。
- **中文路径**：程序目录改用 `GetModuleFileNameW`，`LOCALAPPDATA`/`USERPROFILE`/数据目录环境变量走宽字符 API，安装到 `C:\Users\中文名\...` 不会再把 GBK 字节当 UTF-8 显示。
- **GUI 截断**：状态栏和模型提示缓冲区从 600/1024 扩到 4096，避免长中文路径/多网卡地址在 UTF-8 字符中间截断。
- **macOS 日志**：`sys.stdout/stderr` 固定 UTF-8，`start-macos.sh` 设置 `PYTHONIOENCODING=utf-8`，launchd/SSH 下不再抛编码异常。
- **Linux/macOS 控制台**：启动时 `setlocale(LC_ALL, "")`，中文日志按 UTF-8 输出；网页响应统一 `charset=utf-8`。

## 1.9.0 修复重点
- **引擎缺失根因**：Windows 自动下载引擎原来解压到 `程序目录\engine`，zip 顶层又是 `engine/`，变成 `engine\engine\sd-server.exe`；现在解压到程序根目录，并增加 `gh-proxy` 镜像重试。
- **旧配置自愈**：启动时检查 `engine_path`，文件失效就重新探测并写回，不再一直拿旧路径启动。
- **多路径查找**：`find_engine` 覆盖 `engine/`、`bin/`、`runtime/`、程序根目录、`engine/engine/`、`engine/bin/`。
- **Linux 启动**：`start.sh` 改为进入脚本目录执行 `./etserver`，不再 `cd ..` 后找不到 `bin/etserver`。
- **macOS 启动器**：修复 `ROOT` 少一层、缺 `web/admin.html`、引擎 URL 停在 1.8.1。
- **包内引擎**：Windows 带 `sd-server.exe + libomp.dll`，Linux 带 40 MB `sd-server`，首次启动不再下载。
- 保留 1.8.x 的模型完整性、断点续传、多位置自检、`engine_args` 配置对称等修复。

## 目录
```
data/
├─ models/      # 唯一模型仓库（界面显示绝对路径）
├─ config/etserver.conf
├─ logs/server.log
└─ run/
```

## 构建
Linux: `./build.sh`
Windows: `./build.sh win`（需要 `x86_64-w64-mingw32-gcc`）

## 验证
- `etserver --selftest`：全部 PASS
- `etserver --diag`：显示程序目录、数据目录、模型仓库、配置文件、引擎、模型可用性与网络
- 实测：DreamShaper 8 / 4 steps / 256×256 通过 `/sdapi/v1/txt2img` 出图（约 60s CPU）
