# TD20 data flow

No data flow changes. The only runtime path touched is the existing one:

```mermaid
flowchart LR
  S[SummaryService] -->|LlmClient.complete| O[OllamaLlmClient] -->|POST /api/chat| H[Ollama]
  O -->|LlmReply or LlmException TIMEOUT/CONNECTION/OTHER| S
```
