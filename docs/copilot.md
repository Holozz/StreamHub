# 在主播控制台启用 LiveCopilot

助手面板位于主播控制台的视频和数据卡下方。进入控制台时，页面通过网关查询最近场次。每次发送前再次查询，若场次变了，页面会清理上一场对话并提示主播确认问题。点击「新对话」会更换会话标识。

## 准备平台

1. 按 [StreamHub 快速开始](../README.md#四快速开始)启动平台，登录房主账号并创建直播间。
2. 从控制台地址 `/creator/rooms/42` 取得房间编号。查询 `GET /api/v1/live/rooms/42`，读取 `data.anchorId`。下文用房间 42、房主 17 举例。
3. 修改 StreamHub 根目录的 `.env`。将两个占位符替换成不同的随机凭据。示例适用于 Docker Desktop 运行网关、宿主机运行 LiveCopilot。

```dotenv
STREAMHUB_COPILOT_ENABLED=true
STREAMHUB_COPILOT_URI=http://host.docker.internal:8000
STREAMHUB_COPILOT_ROOM_IDS=42
STREAMHUB_COPILOT_TOKEN=<授权凭据>
STREAMHUB_COPILOT_SYNC_TOKEN=<同步凭据>
```

运行 `docker compose up -d --build --wait live-service gateway-service` 使配置生效。多个房间用英文逗号分隔，服务地址只填写协议、主机和端口。前端沿用网关登录凭据，内部令牌只配置在服务端。

## 连接助手

在 LiveCopilot 仓库查看 `docs/local-live.md` 完成数据库迁移和启动。两边的授权凭据与同步凭据需逐项相同。默认端口下，本机助手访问 `http://127.0.0.1:8081` 校验登录、访问 `http://127.0.0.1:8083` 获取授权和弹幕。启用 Redis 以支持连续追问。

设置 `LIVE_WORKER_ENABLED=true` 和 `LIVE_WORKER_ROOMS=[{"room_id":"42","principal_id":"17"}]` 后，后台同步跟随获准房间最近一次开播。需要继续补拉更早的场次时，在 LiveCopilot 的 `LIVE_WORKER_SESSIONS` 中单独指定。

## 试用和排查

| 操作 | 预期与排查 |
| --- | --- |
| 打开主播控制台 | 房主能看到助手。面板缺失时检查 [场次接口](api.md#主播助手) 的状态、白名单及两个服务的开关。 |
| 开播并发弹幕 | 从观众页发送几条同主题弹幕，等待同步后问「总结最近五分钟的观众反馈」。消息不足时查本场落库记录和 worker 日志。 |
| 分析后追问 | 先分析话题，再问「刚才提到的第一个话题是什么？」。核对编号和时间。点击「新对话」后再问同一句，应要求补充材料。 |
| 生成候选 | 在 LiveCopilot 开启草稿能力并配置模型，输入「写两条欢迎新观众的弹幕」。复制后由主播自行决定是否发送。 |
| 重新开播 | 查看新的场次编号，发送新弹幕并核对引用。后台按房间同步时无需重启。 |

当前数据源为弹幕。真实网关隔离联调已覆盖房主权限、重新开播与后台同步。前端组件测试覆盖连续对话与切场，真实浏览器推流和生成质量仍需单独验证。

[控制台组件](../frontend/src/components/LiveCopilotPanel.vue) · [前端请求](../frontend/src/api/copilot.ts) · [场次及授权接口](../live-service/src/main/java/com/streamhub/live/CopilotController.java) · [网关路由](../gateway-service/src/main/java/com/streamhub/gateway/CopilotRoutes.java)
