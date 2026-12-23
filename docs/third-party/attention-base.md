# 来源与构建差异

DeepThink 基于 [OmniBot 源码](https://github.com/omnimind-ai/OmniBot/tree/9e681c11a295a654dd90c714f95ff1132ee8ce94)，基线提交为 `9e681c11a295a654dd90c714f95ff1132ee8ce94`。保留原项目的源码标识、第三方声明和 [LICENSE](../../LICENSE)。再分发和商用前请核对原许可及各依赖的条款。

基线编译遇到旧版 libtalloc 2.5.0 包在配置的镜像中无法下载。嵌入式终端构建脚本改用 libtalloc 2.6.0 并同步 SHA-256 校验值。缺少 Git 元数据时构建信息回退到 archive。Windows 检出固定 `tools/pi-acp` 为 LF，避免安装归档摘要受行尾影响。
