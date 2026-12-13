// MuseWrite 端到端自测用的 mock OpenAI 兼容服务（只在本机跑）
// 用法: node tools/mock-openai.mjs 18080
import http from "node:http"

const port = Number(process.argv[2] || 18080)
const CANDIDATES = [
  "他推开走廊尽头的门，灯管闪了一下，灰尘在光里悬着。",
  "桌上的水杯轻轻震了一下，水面浮起一圈细纹，窗外有车灯扫过。",
  "她把外套挂回椅背，抬手按了按袖口，转身走向敞开的楼梯口。",
]

const server = http.createServer((req, res) => {
  let body = ""
  req.on("data", (c) => { body += c })
  req.on("end", () => {
    console.log(new Date().toISOString(), req.method, req.url, "len=" + body.length)
    if (req.url.startsWith("/v1/models")) {
      res.writeHead(200, { "content-type": "application/json" })
      res.end(JSON.stringify({ object: "list", data: [{ id: "Qwen3.5" }, { id: "mock-model" }] }))
      return
    }
    if (req.url.startsWith("/v1/chat/completions")) {
      const content = JSON.stringify(CANDIDATES)
      res.writeHead(200, { "content-type": "application/json" })
      res.end(JSON.stringify({ id: "mock", object: "chat.completion", choices: [{ index: 0, message: { role: "assistant", content } }] }))
      return
    }
    res.writeHead(404); res.end("not found")
  })
})
server.listen(port, "0.0.0.0", () => console.log("mock openai on 0.0.0.0:" + port))
