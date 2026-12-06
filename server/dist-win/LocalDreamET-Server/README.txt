Nightmare Road-ET Server v1.8.2 (win64, 完整引擎)
=================================================
1. 双击 etserver.exe 启动（界面 + 控制台日志）。
2. 引擎在 engine\：sd-server.exe（45MB（含内置网页 UI），MinGW 静态构建，含 CLIP/T5/UMT5/Gemma/Mistral/Qwen 全量词表）
   + libomp.dll。SD1.5/SD2.x/SDXL/Flux/Qwen-Image 等均可加载，不再需要 VC++ 运行库。
3. 模型放 models\，界面“切换已下载模型”选择；或 config\etserver.conf 填 model_path。
4. 「校验 API Key」勾选=调用方必须带 Bearer 密钥；不勾=任何人可调用。
5. 「临时出租」：设小时数→生成一次性 Key、绑定端口、rent_until 持久化，到期自动收回。
6. 出图 503 时响应体带 engine_missing / exit_code / loading_seconds；
   界面状态会显示“引擎反复退出（0xXXXX：原因）”，按码定位。
7. 引擎参数可在 config 的 engine_args 追加：--type f16 / q8_0 / --vae 等。

8. v1.8.2：/admin 页面改为每连接独立缓冲，修复多线程同时打开管理页时内容互相覆盖的问题。
