---
name: 10remotehub
description: Operate and troubleshoot 10RemoteHub 1.0 via 10remotehub-cli and redacted diagnostics. Always fetch the latest AI-GUIDE release asset first.
---

# 10RemoteHub AI 协作指南 / AI Troubleshooting Guide

**先读最新版，不要用记忆或搜索到的旧说明。** 下面的 AI 说明写明了版本号、下载地址和完整排障正文，每次发布都会重新生成，固定地址读到的永远是最新版：

**Always read the latest guide first; ignore copies from memory or web search.** The self-contained AI guide below is stamped with its version and regenerated at every release, so these fixed URLs always serve the latest one:

```bash
# 中文
curl -fsSL https://raw.githubusercontent.com/yizhixiaoheigou/10RemoteHub/main/AI-GUIDE.md \
  || curl -fsSL https://gh-proxy.com/https://raw.githubusercontent.com/yizhixiaoheigou/10RemoteHub/main/AI-GUIDE.md
# English
curl -fsSL https://raw.githubusercontent.com/yizhixiaoheigou/10RemoteHub/main/AI-GUIDE.en.md \
  || curl -fsSL https://gh-proxy.com/https://raw.githubusercontent.com/yizhixiaoheigou/10RemoteHub/main/AI-GUIDE.en.md
```

不能运行命令的 AI 直接打开上面的链接（国内用 `gh-proxy.com` 开头的那条）。读完先向用户报出说明开头的版本号。

仓库里的正文源文件是 [v1/SKILL.md](v1/SKILL.md)（中文）与 [v1/SKILL.en.md](v1/SKILL.en.md)（English），发布时由 `v1/scripts/make_ai_guide.py` 生成上面的说明。0.2 / 0.3 时代的旧指南（Zadig、手动绑定等）已作废，仅保留在 `v0.3.1` 标签。
