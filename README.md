# 如何在自己的项目里完成一个基于 AI 的联网搜索功能

> 一个使用 Tavily + DeepSeek + Spring Boot 完成的最小可运行 MVP

项目名称：**local-agent**  
公开仓库：<https://github.com/thebigboy/local-agent>

大语言模型掌握的知识通常存在截止时间，也无法天然获得今天的新闻、实时版本、价格、政策或网页内容。要让 AI 回答这类问题，需要在模型与互联网之间增加一个可控的搜索工具。

这个项目展示了一种尽可能简单、同时具备完整调用闭环的实现：

- 使用 **DeepSeek** 理解问题、决定是否搜索并生成最终回答。
- 使用 **Tavily** 查询互联网并返回适合大模型消费的搜索结果。
- 使用 **Spring Boot WebFlux** 编排模型和工具调用。
- 对外提供兼容 DeepSeek/OpenAI Chat Completions 的接口。
- 同时支持完整 JSON 和 SSE 流式输出。
- 提供一个可以直接使用的交互式问答页面。
- 可在页面中查看 Tavily 的查询入参、搜索输出和结果链接。

本项目适合用来理解 AI Agent 最核心的工具调用流程，也可以作为现有 Java 项目接入联网问答能力的起点。

## 1. 最终效果

项目启动后，可以通过两种方式使用：

1. 浏览器访问 `http://localhost:8080/`，使用交互式问答页面。
2. 调用 `POST /v1/chat/completions`，接入已有系统或其他 DeepSeek/OpenAI 客户端。

页面支持：

- 多轮对话。
- 开启或关闭联网搜索。
- DeepSeek SSE 流式回答。
- 实时展示 Agent 研究状态。
- 展示 Tavily 搜索 INPUT 和 OUTPUT。
- 展示搜索结果标题、摘要和来源链接。
- 停止生成和清空会话。

## 2. MVP 架构

```mermaid
flowchart LR
    A[浏览器或 API 调用方] --> B[ChatCompletionController]
    B --> C[WebSearchAgentService]
    C --> D[DeepSeek 工具决策]
    D -->|返回 tool_calls| E[TavilyTool]
    E --> F[Tavily Search API]
    F --> E
    E --> C
    C --> G[DeepSeek 最终回答]
    G -->|JSON 或 SSE| A
```

一次开启联网的请求通常包含两个阶段：

### 2.1 研究阶段

`WebSearchAgentService` 把 `tavily_search` 描述成一个 function tool，并和用户消息一起发送给 DeepSeek。

DeepSeek 可以选择：

- 不调用工具，直接进入回答阶段。
- 返回 `tool_calls`，要求系统执行 Tavily 搜索。
- 根据第一次搜索结果再次调用搜索工具。

项目默认最多允许 4 轮工具调用，避免模型无限搜索。

### 2.2 最终回答阶段

系统把 Tavily 搜索结果以 `role=tool` 消息追加到上下文，再请求 DeepSeek 生成最终答案。

如果客户端设置 `stream=true`，最终答案会以 SSE chunk 持续返回。工具调用过程通过单独的 `agent_process` 事件返回，不会伪装成模型正文。

## 3. 为什么选择 Tavily + DeepSeek

### DeepSeek

DeepSeek 提供兼容 OpenAI 风格的 Chat Completions API，并支持 function calling。Java 端不需要引入专用 SDK，使用 `WebClient` 即可调用。

### Tavily

Tavily 是面向 AI Agent 的搜索服务。相比直接抓取搜索引擎 HTML，它直接返回结构化 JSON，包括标题、URL、摘要、相关度和可选聚合答案，更适合作为 tool result 交给大模型。

### Spring Boot WebFlux

WebFlux 的 `Mono`、`Flux` 和 `WebClient` 可以自然表达以下流程：

- 非阻塞调用 DeepSeek。
- 非阻塞调用 Tavily。
- 串联多轮工具调用。
- 将 DeepSeek SSE 逐块转发给前端。
- 在最终回答前插入自定义 Agent 过程事件。

## 4. 项目主要目录

```text
local-agent/
├── pom.xml
├── README.md
├── .env.example
├── .mvn/
│   └── settings.xml
└── src/
    ├── main/
    │   ├── java/com/example/websearchagent/
    │   │   ├── WebSearchAgentApplication.java
    │   │   ├── client/
    │   │   │   ├── DeepSeekClient.java
    │   │   │   └── TavilyClient.java
    │   │   ├── config/
    │   │   ├── controller/
    │   │   │   └── ChatCompletionController.java
    │   │   └── service/
    │   │       ├── TavilyTool.java
    │   │       └── WebSearchAgentService.java
    │   └── resources/
    │       ├── application.yml
    │       ├── logback-spring.xml
    │       └── static/
    │           ├── index.html
    │           ├── app.css
    │           └── app.js
    └── test/
```

核心类职责：

| 类 | 职责 |
| --- | --- |
| `ChatCompletionController` | 提供 `/v1/chat/completions`、健康检查和模型列表接口 |
| `WebSearchAgentService` | 编排研究阶段、工具循环、过程事件和最终回答 |
| `DeepSeekClient` | 调用 DeepSeek 非流式和流式接口 |
| `TavilyTool` | 解析 DeepSeek 的 tool call 并转换成 tool message |
| `TavilyClient` | 调用 Tavily Search API 并裁剪搜索结果 |
| `AgentProperties` | 从环境变量读取服务地址、Key 和 Agent 参数 |

## 5. 启动前准备

### 5.1 本地软件

请确认本机已经安装：

| 软件 | 要求 | 检查命令 |
| --- | --- | --- |
| Git | 任意较新版本 | `git --version` |
| JDK | Java 8 或更高 | `java -version` |
| Maven | 3.6 或更高 | `mvn -version` |
| IntelliJ IDEA | Community 或 Ultimate 均可 | 可选 |

本项目基于 Spring Boot 2.7.18，可以在 Java 8 上运行。如果你的项目已经使用 Java 17，也可以直接运行。

### 5.2 申请 API Key

需要准备两个 Key：

1. 在 [DeepSeek 开放平台](https://platform.deepseek.com/) 创建 DeepSeek API Key。
2. 在 [Tavily](https://app.tavily.com/) 创建 Tavily API Key。

不要把真实 Key 写入 `application.yml`、README 或提交到 Git。项目只从环境变量读取 Key。

### 5.3 检查端口

默认使用 `8080` 端口。如果端口已被占用，可以配置：

```bash
export SERVER_PORT=8081
```

## 6. Checkout 项目

从 GitHub checkout `main` 分支：

```bash
git clone https://github.com/thebigboy/local-agent.git
cd local-agent
git checkout main
```

`main` 是默认分支，因此通常也可以省略 `git checkout`：

```bash
git clone https://github.com/thebigboy/local-agent.git
cd local-agent
```

检查项目文件：

```bash
ls pom.xml src/main/resources/application.yml
```

## 7. 配置环境变量

### 7.1 macOS 或 Linux

在启动服务的同一个 Terminal 中执行：

```bash
export DEEPSEEK_API_KEY="your-deepseek-key"
export TAVILY_API_KEY="your-tavily-key"
export LOG_PATH="./logs"
```

验证变量是否存在，但不要打印 Key 内容：

```bash
test -n "$DEEPSEEK_API_KEY" && echo "DEEPSEEK_API_KEY is set"
test -n "$TAVILY_API_KEY" && echo "TAVILY_API_KEY is set"
```

### 7.2 Windows PowerShell

```powershell
$env:DEEPSEEK_API_KEY="your-deepseek-key"
$env:TAVILY_API_KEY="your-tavily-key"
$env:LOG_PATH="./logs"
```

这些变量只对当前 Terminal 或 PowerShell 会话有效。关闭窗口后，需要重新设置。

## 8. 使用命令行启动

项目提供了 `.mvn/settings.xml`，它使用 Maven Central，并把 Maven 依赖缓存到项目内的 `.m2/repository`。这样可以避免本机全局 Maven 镜像不可用或无写权限的问题。

执行：

```bash
mvn -s .mvn/settings.xml spring-boot:run
```

看到以下日志表示启动成功：

```text
Netty started on port 8080
Started WebSearchAgentApplication
```

打开：

- 问答页面：`http://localhost:8080/`
- 健康检查：`http://localhost:8080/v1/health`
- 模型列表：`http://localhost:8080/v1/models`

健康检查命令：

```bash
curl http://localhost:8080/v1/health
```

期望响应：

```json
{"status":"ok"}
```

## 9. 使用 IntelliJ IDEA 启动

### 9.1 导入项目

1. 在 IDEA 中选择 `File -> Open`。
2. 选择项目根目录或 `pom.xml`。
3. 选择 `Open as Project`。
4. 等待 Maven 依赖加载完成。

如果 IDEA 使用了不可用的全局 Maven 镜像，可以进入：

```text
Settings -> Build, Execution, Deployment -> Build Tools -> Maven
```

将 User settings file 设置为：

```text
<项目目录>/.mvn/settings.xml
```

### 9.2 设置 JDK

进入：

```text
File -> Project Structure -> Project
```

将 Project SDK 设置为 Java 8 或更高版本。

### 9.3 创建启动配置

进入 `Run -> Edit Configurations`，新建 `Application`：

```text
Name: Local Agent
Main class: com.example.websearchagent.WebSearchAgentApplication
Working directory: <项目目录>/local-agent
Use classpath of module: local-agent
JRE: Project SDK
```

在 `Environment variables` 中使用键值编辑器增加：

```text
DEEPSEEK_API_KEY = your-deepseek-key
TAVILY_API_KEY   = your-tavily-key
LOG_PATH         = target/local-logs
```

IDEA 环境变量中不要填写 `export`，也不要给值增加额外引号。

特别注意：从 macOS 图标启动的 IDEA 通常不会继承 Terminal 中通过 `export` 设置的变量。即使 Terminal 中已经配置 Key，仍应在 IDEA Run Configuration 中单独配置。

运行 `WebSearchAgentApplication`，然后访问 `http://localhost:8080/`。

## 10. 完整配置说明

配置定义位于 `src/main/resources/application.yml`。

| 环境变量 | 必填 | 默认值 | 说明 |
| --- | --- | --- | --- |
| `DEEPSEEK_API_KEY` | 是 | 无 | DeepSeek API Key |
| `TAVILY_API_KEY` | 是 | 无 | Tavily API Key |
| `DEEPSEEK_BASE_URL` | 否 | `https://api.deepseek.com` | DeepSeek API 地址 |
| `TAVILY_BASE_URL` | 否 | `https://api.tavily.com` | Tavily API 地址 |
| `DEEPSEEK_MODEL` | 否 | `deepseek-chat` | 默认模型 |
| `AGENT_MAX_TOOL_ROUNDS` | 否 | `4` | 最大工具调用轮数 |
| `SERVER_PORT` | 否 | `8080` | HTTP 服务端口 |
| `LOG_PATH` | 否 | `/app/logs/local-agent` | `agent.log` 所在目录 |

本地开发建议设置：

```bash
export LOG_PATH="./logs"
```

Linux 服务器或容器中不设置 `LOG_PATH` 时，日志默认写入：

```text
/app/logs/local-agent/agent.log
```

运行服务的用户需要对该目录拥有写权限。

## 11. 调用非流式接口

```bash
curl http://localhost:8080/v1/chat/completions \
  -H 'Content-Type: application/json' \
  -d '{
    "model": "deepseek-chat",
    "messages": [
      {"role": "user", "content": "搜索并总结今天的 AI 行业新闻，附来源链接"}
    ],
    "stream": false,
    "web_search": true
  }'
```

`stream=false` 时返回完整的 `chat.completion` JSON。

## 12. 调用流式接口

```bash
curl -N http://localhost:8080/v1/chat/completions \
  -H 'Content-Type: application/json' \
  -d '{
    "model": "deepseek-chat",
    "messages": [
      {"role": "user", "content": "Spring Boot 最近有什么重要更新？附来源链接"}
    ],
    "stream": true,
    "web_search": true,
    "include_agent_process": true
  }'
```

字段说明：

| 字段 | 默认值 | 说明 |
| --- | --- | --- |
| `stream` | `false` | 是否使用 SSE 流式响应 |
| `web_search` | `true` | 是否允许 Agent 调用 Tavily |
| `include_agent_process` | `false` | 是否返回 Agent 工具过程事件 |

`web_search` 和 `include_agent_process` 是本项目增加的内部字段，发送给 DeepSeek 前会被删除。

## 13. SSE 响应说明

开启 `include_agent_process` 后，研究阶段会额外返回：

```text
event:agent_process
data:{"type":"tool_started","tool":"tavily_search","input":{"query":"Spring news"}}

event:agent_process
data:{"type":"tool_completed","tool":"tavily_search","output":{"results":[]}}
```

最终回答仍使用 DeepSeek 兼容 chunk：

```text
data:{"object":"chat.completion.chunk","choices":[{"delta":{"content":"Spring"}}]}

data:[DONE]
```

过程事件只展示可审计的工具调用状态、输入和输出，不展示模型内部隐藏思维链。

如果不传 `include_agent_process=true`，接口只返回标准的 DeepSeek chunk，便于接入现有兼容客户端。

## 14. 如何把这个能力迁移到自己的 Java 项目

最小迁移可以分为以下步骤：

### 第一步：增加外部服务配置

为 DeepSeek 和 Tavily 配置 `base-url` 与 `api-key`，Key 必须从环境变量或密钥管理服务读取。

### 第二步：实现 DeepSeek Client

至少提供两个方法：

- 非流式 `complete()`：用于研究阶段和工具决策。
- 流式 `stream()`：用于最终回答。

### 第三步：定义搜索工具

向模型声明一个 function tool：

```json
{
  "type": "function",
  "function": {
    "name": "tavily_search",
    "description": "Search the public web for current and factual information.",
    "parameters": {
      "type": "object",
      "properties": {
        "query": {"type": "string"},
        "max_results": {"type": "integer"}
      },
      "required": ["query"]
    }
  }
}
```

### 第四步：执行工具循环

如果 DeepSeek 返回 `tool_calls`：

1. 将 assistant tool-call message 加入消息列表。
2. 读取 `function.arguments`。
3. 调用 Tavily。
4. 将搜索结果构造成 `role=tool` message。
5. 再次调用 DeepSeek。
6. 达到最大轮数后停止继续调用工具。

### 第五步：生成最终回答

工具阶段结束后，移除内部 `tools`、`tool_choice`、`web_search` 等字段，再调用 DeepSeek 生成面向用户的回答。

### 第六步：提供流式接口

将 DeepSeek SSE 转换为 `Flux<ServerSentEvent<String>>`，同时根据需要插入独立的过程事件。不要把工具 JSON 混进最终回答正文。

## 15. 日志

项目使用 Logback 记录：

- DeepSeek 非流式请求和响应。
- DeepSeek 流式请求及每个 SSE chunk。
- Tavily 请求和原始响应。
- 外部服务异常。

默认日志：

```text
/app/logs/local-agent/agent.log
```

日志按日期和 100MB 大小滚动，保留 30 天，总大小上限为 3GB。

日志不会主动打印 Authorization header 或 API Key，但会包含用户问题、模型回答和搜索结果。生产环境需要限制日志访问权限，并根据业务合规要求进行脱敏。

## 16. 测试和打包

运行测试：

```bash
mvn -s .mvn/settings.xml test
```

生成可执行 JAR：

```bash
mvn -s .mvn/settings.xml package
```

启动 JAR 前先配置环境变量，然后执行：

```bash
java -jar target/local-agent-0.0.1-SNAPSHOT.jar
```

## 17. 常见问题

### `TAVILY_API_KEY is not configured`

原因：启动进程没有读取到 `TAVILY_API_KEY`。

检查：

```bash
test -n "$TAVILY_API_KEY" && echo "configured" || echo "missing"
```

如果从 IDEA 启动，请在 Run Configuration 的 Environment variables 中配置，而不是只在 Terminal 执行 `export`。

### `DEEPSEEK_API_KEY is not configured`

处理方式与 Tavily 相同，需要确保 Key 位于实际启动 Spring Boot 的进程环境中。

### `Port 8080 was already in use`

修改端口：

```bash
export SERVER_PORT=8081
mvn -s .mvn/settings.xml spring-boot:run
```

### 无法写入 `/app/logs/local-agent`

本地开发设置可写目录：

```bash
export LOG_PATH="./logs"
```

### Maven 仍然访问不可用的内网仓库

确认启动命令包含：

```bash
-s .mvn/settings.xml
```

并在 IDEA Maven 设置中选择项目内的 `.mvn/settings.xml`。

### 开启联网后，页面要等待一段时间才出现最终文字

这是正常行为。Agent 会先让 DeepSeek 决定搜索参数，再调用 Tavily，必要时进行多轮搜索，之后才开始最终回答的 token 流。页面会通过“联网过程”展示这段时间内的进度。

## 18. 当前 MVP 的边界

为了保持示例简单，当前版本暂未包含：

- 用户登录、鉴权和限流。
- 会话持久化和数据库。
- API Key 管理后台。
- 搜索结果缓存。
- Token、Tavily 调用次数和成本统计。
- 多租户隔离。
- 客户端自定义工具执行。
- 搜索域名白名单和内容安全审核。

在正式生产使用前，应根据业务补充鉴权、限流、超时、重试、熔断、缓存、审计、敏感信息处理和成本控制。

## 19. 最短启动清单

第一次运行只需要确认：

- [ ] 已安装 Git、JDK 8+ 和 Maven 3.6+。
- [ ] 已 checkout 项目并进入项目根目录。
- [ ] 已申请 DeepSeek API Key。
- [ ] 已申请 Tavily API Key。
- [ ] 已在实际启动进程中配置两个环境变量。
- [ ] 本地开发已将 `LOG_PATH` 设置到可写目录。
- [ ] 已执行 `mvn -s .mvn/settings.xml spring-boot:run`。
- [ ] `http://localhost:8080/v1/health` 返回 `{"status":"ok"}`。
- [ ] 可以打开 `http://localhost:8080/` 完成一次联网问答。
