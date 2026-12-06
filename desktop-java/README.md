# NIGTM Desktop (Java) 4.0.1

Windows 桌面版源码，和 `desktop/` 下的旧原生 C 版不是同一套实现。

## 构建

```bash
# JDK 17+；在 desktop-java/ 下
javac --release 17 -encoding UTF-8 -d build/classes $(find src/main/java -name '*.java')
jar --create --file build/NIGTM.jar --main-class com.nigtm.desktop.App -C build/classes .
```

运行：

```bash
java -jar build/NIGTM.jar
```

## 引擎

`AppEnv.engineCandidates()` 会依次查找：

`engine/`、`bin/`、`engine/Release/`、`resources/engine/`、程序根目录、父目录 `engine/`、父目录、数据目录 `engine/`。

文件必须存在且大于 512 KB。找到后设置 `engineDir`，`SdEngine` 从该目录启动 `sd-cli.exe`，DLL 同目录加载。设置页会显示真实路径；找不到时显示完整搜索报告。

## 打包

`installer.nsi` / `portable.nsi` 使用 `dist/stage` 作为安装内容；stage 需包含：

- `NIGTM.exe`（`launcher.c` 编译）
- `NIGTM.jar`
- `version.txt`
- `engine/`（sd-cli.exe、stable-diffusion.dll、ggml*.dll、VC runtime 等）
- `assets/models.json`

NSIS 编译示例：

```bash
makensis installer.nsi
makensis portable.nsi
```
