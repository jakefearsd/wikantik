---
canonical_id: 01M9B0RASG7TE68MCETTX004YH
title: 'Open-Source Coding Agent Stack: Harnesses, Gateways, and Local Models'
related:
- AgenticCodingHub
- CodingAgentLandscape
- HarnessEngineeringForTeams
- AgentSandboxingAndExecutionIsolation
- SelfHostedCiCdInstallAndAgenticCompute
- SelfHostedAgenticProjectManagement
- OllamaSetup
- ProductionLocalAI
- OpenSourceLLMs
audience:
- humans
- agents
cluster: agentic-coding
type: article
tags:
- open-source
- coding-agents
- aider
- openhands
- cline
- goose
- opencode
- litellm
- vllm
- self-hosted
summary: Build a vendor-neutral coding agent stack with Aider, OpenHands, Cline, Goose,
  OpenCode, LiteLLM budgets, and vLLM or Ollama open-weight coding models.
date: '2026-12-08'
status: active
---
# Open-Source Coding Agent Stack: Harnesses, Gateways, and Local Models

Closed-source coding suites bundle the editor, agent loop, model API, telemetry, and billing into one opaque subscription. That vertical bundle speeds up day-one onboarding, yet it creates three sharp operational risks for engineering teams. First, a pricing change or rate-limit reduction immediately stalls delivery across every developer seat. Second, proprietary instruction formats and custom tool hooks lock institutional knowledge inside one vendor's client. Third, regulated codebases often cannot send every file or autocomplete keystroke to an external third-party endpoint.

An open-source coding agent stack eliminates single-vendor lock-in by separating five layers that evolve at different speeds. Your team can swap an IDE extension for a terminal harness, move spend from one frontier API to another, or shift routine edits onto self-hosted open weights without rewriting repository instructions or CI checks. This blueprint expands the modality taxonomy in [Coding Agent Landscape](CodingAgentLandscape) and pairs directly with the execution boundaries in [Agent Sandboxing and Execution Isolation](AgentSandboxingAndExecutionIsolation), the lifecycle controls in [Harness Engineering for Teams](HarnessEngineeringForTeams), and the compute sizing math in [Self-Hosted CI/CD Installation and Agentic Compute](SelfHostedCiCdInstallAndAgenticCompute).

---

## 1. The Five-Layer Decoupled Open-Source Architecture

Vendor lock-in rarely comes from a single large language model (LLM). It comes from tight coupling between the user interface, the repository context contract, the API proxy, and the execution runtime. Teams avoid that trap by standardizing each interface boundary on open protocols maintained outside any single model vendor.

Two governance milestones made this modular stack practical across small and mid-sized teams. First, the [Model Context Protocol (MCP) specification](https://modelcontextprotocol.io/specification/latest) standardized how coding agents discover tools, query internal wikis, and inspect issue trackers. Second, [AGENTS.md](https://agents.md/) established a shared repository instruction file format readable across terminal, IDE, and cloud agents. In December 2025, the Linux Foundation anchored both standards alongside Block's Goose runtime inside the [Agentic AI Foundation (AAIF)](https://www.linuxfoundation.org/press/linux-foundation-announces-the-formation-of-the-agentic-ai-foundation) ([aaif.io](https://aaif.io/)).

The architecture diagram below traces how requests move from open-source coding harnesses through shared contracts, a budget-enforcing model gateway, isolated execution sandboxes, and hybrid inference backends. Click any linked node to open its corresponding Wikantik reference guide.

```mermaid
flowchart TD
    DEV["Engineering Team\n(IDE, Terminal, Issue Queue)"] --> HARNESS["Layer 5: Open-Source Agent Harnesses\n(Aider, OpenCode, Cline, Roo Code, Goose, OpenHands)"]
    HARNESS --> CONTRACT["Layer 4: Shared Context & Tool Plane\n(AGENTS.md + MCP Servers + Wikantik)"]
    HARNESS --> GATEWAY["Layer 3: Model Gateway & Spend Control\n(LiteLLM Proxy + Virtual Keys + Caps)"]
    HARNESS --> SANDBOX["Layer 2: Execution Isolation\n(Bubblewrap, Rootless Docker, gVisor, Firecracker)"]

    GATEWAY -->|"70-80% Routine Edits & FIM"| LOCAL["Layer 1A: Self-Hosted Open Weights\n(vLLM / SGLang / Ollama / llama.cpp)"]
    GATEWAY -->|"20-30% Hard Planning & Review"| CLOUD["Layer 1B: Multi-Provider Cloud APIs\n(Frontier Fallback + Open-Weight Hosts)"]

    SANDBOX --> CI["Self-Hosted CI/CD & Merge Queue\n(Forgejo / GitHub Actions + Linters)"]
    LOCAL -.->|"OpenAI-Compatible API"| GATEWAY

    click HARNESS "/wiki/CodingAgentLandscape" "Coding Agent Landscape"
    click CONTRACT "/wiki/HarnessEngineeringForTeams" "Harness Engineering for Teams"
    click SANDBOX "/wiki/AgentSandboxingAndExecutionIsolation" "Agent Sandboxing and Execution Isolation"
    click LOCAL "/wiki/ProductionLocalAI" "Production Local AI"
    click CI "/wiki/SelfHostedCiCdInstallAndAgenticCompute" "Self-Hosted CI/CD and Agentic Compute"
```

This five-layer split isolates churn. Model rankings shift every quarter, and harness ergonomics improve every month. Because every layer speaks OpenAI-compatible HTTP, MCP JSON-RPC, or standard Linux container interfaces, teams replace any single component in an afternoon instead of retraining engineers across an entire workflow.

---

## 2. Open-Source Coding Agents Compared Across Every Modality

No single coding agent fits every engineering task. Inline autocomplete demands sub-200 millisecond latency, interactive multi-file refactoring requires clean git diffs and rapid test feedback, and unattended issue-to-PR work demands strong container isolation. Production teams typically pair two or three open-source clients that share the same `AGENTS.md` file, MCP endpoints, and LiteLLM proxy URL.

Figure 1 maps ten leading open-source coding agents across autonomous task horizon and infrastructure footprint, alongside the five swap boundaries that keep the stack portable.

![Two-panel figure mapping ten open-source coding agents by autonomous task horizon versus operational footprint on the left and showing the decoupled five-layer open-source stack architecture on the right](oss-agent-stack-matrix.png)

*Figure 1: Left — Ten open-source coding agents plotted by typical autonomous task horizon (single-line completion to unattended issue-to-PR execution) against operational infrastructure footprint. Right — The five decoupled layers that prevent vendor lock-in when swapping harnesses, gateways, or weights.*

The table below compares the canonical repository, license, primary surface, edit mechanism, and ideal production fit for all ten tools.

| Agent | Canonical Repository | License | Primary Modality | Context & Edit Mechanism | Best Engineering Fit |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **Aider** | [Aider-AI/aider](https://github.com/Aider-AI/aider) | Apache 2.0 | Terminal CLI | Tree-sitter repo map; search/replace & unified diffs; auto git commit | Fast terminal pair programming, strict git hygiene, architect/editor split |
| **OpenCode** | [anomalyco/opencode](https://github.com/anomalyco/opencode) | MIT | Terminal TUI & Desktop | Dual Plan/Build agents; auto LSP loading; native MCP; multi-session | Modern open alternative to Claude Code with provider-agnostic routing |
| **Cline** | [cline/cline](https://github.com/cline/cline) | Apache 2.0 | VS Code Extension | Human-in-the-loop Plan/Act modes; terminal + browser + MCP tools | Approval-gated multi-file edits inside VS Code with visual diff review |
| **Roo Code** | [RooCodeInc/Roo-Code](https://github.com/RooCodeInc/Roo-Code) | Apache 2.0 | VS Code Extension | Custom persona modes (Architect, Code, Debug, Orchestrator); per-mode models | Teams wanting fine-grained custom modes and role-specific model routing |
| **Goose** | [aaif-goose/goose](https://github.com/aaif-goose/goose) | Apache 2.0 | Desktop App & CLI | MCP-first extensible runtime; recipes for repeatable multi-step tasks | Enterprise cross-functional automation governed by Linux Foundation AAIF |
| **OpenHands** | [OpenHands/OpenHands](https://github.com/OpenHands/OpenHands) | MIT | Headless Web / Sandbox | Event-stream agent server + isolated Docker or Kubernetes action runtime | Async issue-to-PR automation, batch migrations, and CI remediation |
| **SWE-agent / mini-SWE-agent** | [SWE-agent/SWE-agent](https://github.com/SWE-agent/SWE-agent) | MIT | Headless CLI / Research | Agent-Computer Interface (ACI) or bash-only 100-line loop (`mini-SWE-agent`) | Benchmark harnesses, reproducible evaluations, and lightweight CI bots |
| **Continue.dev** | [continuedev/continue](https://github.com/continuedev/continue) | Apache 2.0 | VS Code & JetBrains | FIM tab autocomplete, inline edit, `@` context providers, Hub YAML configs | Standardized IDE autocomplete + chat across mixed VS Code and JetBrains teams |
| **Tabby** | [TabbyML/tabby](https://github.com/TabbyML/tabby) | Apache 2.0 | Self-Hosted Server + IDE | Rust inference & repo RAG server; fill-in-the-middle (FIM) completion | Air-gapped or privacy-strict teams replacing GitHub Copilot autocomplete |
| **Zed** | [zed-industries/zed](https://github.com/zed-industries/zed) | GPL-3.0 / Apache 2.0 | Native Rust Editor | Native Agent Panel, inline assistant, edit predictions, external ACP agents | Latency-sensitive developers wanting native Rust speed and multi-model control |

### 2.1 Terminal-First Harnesses: Aider and OpenCode

[Aider](https://aider.chat/) pioneered git-native terminal pair programming. It builds a Tree-sitter symbol map ranked by file-reference centrality instead of flooding the prompt with raw files. Each accepted edit becomes an atomic git commit, making `git revert` painless when an approach fails. Aider's **architect/editor mode** pairs a strong reasoning model for planning with a cheaper model for formatting search-and-replace edits, cutting cost per task by 40% to 60%.

[OpenCode](https://opencode.ai/) — maintained by Anomaly at [anomalyco/opencode](https://github.com/anomalyco/opencode) (formerly `sst/opencode`) — ships an MIT-licensed terminal user interface (TUI) and desktop app. Pressing `Tab` switches between a read-only **Plan** agent and a write-enabled **Build** agent. Automatic Language Server Protocol (LSP) integration feeds compiler and type errors directly back to the model after each edit. Because OpenCode speaks MCP and any OpenAI-compatible proxy or local Ollama server, teams adopt it as a drop-in open alternative to proprietary CLI harnesses.

### 2.2 IDE Extensions and Native Editors: Cline, Roo Code, Continue.dev, and Zed

- **[Cline](https://docs.cline.bot/)** (`cline/cline`) runs inside VS Code with distinct **Plan** and **Act** modes and human approval prompts before file edits, shell commands, or browser steps. Live token and dollar counters expose runaway context early.
- **[Roo Code](https://docs.roocode.com/)** (`RooCodeInc/Roo-Code`) forked from early Cline to support custom agent personas (`Architect`, `Coder`, `Debugger`, `Security-Reviewer`). Each mode binds its own LiteLLM alias and file-edit regex scope.
- **[Continue.dev](https://docs.continue.dev/)** (`continuedev/continue`) bridges mixed VS Code and JetBrains teams via declarative `config.yaml` files that split fast fill-in-the-middle autocomplete from chat/edit models while sharing MCP servers.
- **[Zed](https://zed.dev/docs/ai/overview)** (`zed-industries/zed`) embeds AI panels and edit predictions inside a GPU-accelerated Rust editor, connecting directly to Ollama, LiteLLM, or external open agents with minimal keystroke latency.

### 2.3 MCP-First Enterprise Workbenches: Goose

Built at Block and contributed to the Linux Foundation's Agentic AI Foundation, **[Goose](https://goose-docs.ai/)** ([aaif-goose/goose](https://github.com/aaif-goose/goose), formerly `block/goose`) models every tool — shell, git, Jira, databases, or internal wikis — as a permissioned MCP extension. Goose provides a CLI, a desktop app, and shareable YAML **recipes** across 85+ providers and local models.

### 2.4 Autonomous Sandbox Agents and Self-Hosted Completion: OpenHands, SWE-agent, and Tabby

Unattended issue-to-PR tasks belong off developer laptops. **[OpenHands](https://docs.openhands.dev/)** ([OpenHands/OpenHands](https://github.com/OpenHands/OpenHands), formerly `All-Hands-AI/OpenHands`) separates its orchestration server from an isolated Docker or Kubernetes **Action Execution Runtime** equipped with a shell, editor, and browser.

Princeton's **[SWE-agent](https://github.com/SWE-agent/SWE-agent)** ([Yang et al., 2024](https://arxiv.org/abs/2405.15793)) introduced constrained Agent-Computer Interfaces (ACIs) for issue repair. Its sibling, **[mini-SWE-agent](https://github.com/SWE-agent/mini-swe-agent)**, trims the loop to roughly 100 lines of Python over stateless bash calls — proving clean sandbox execution often rivals complex multi-agent stacks.

Finally, **[Tabby](https://tabby.tabbyml.com/)** ([TabbyML/tabby](https://github.com/TabbyML/tabby)) is a Rust self-hosted code-completion server with private repository indexing, delivering sub-200 ms fill-in-the-middle suggestions for air-gapped or privacy-strict teams.

---

## 3. Model Gateway, Routing, and Hard Spend Control with LiteLLM

Connecting every developer's IDE and CI runner directly to upstream model APIs creates four immediate operational failures: raw provider API keys sprawl across laptops, finance loses per-team visibility, a single runaway agent loop can burn thousands of dollars overnight, and switching providers requires updating every developer's local settings.

Deploying **[LiteLLM Proxy](https://github.com/BerriAI/litellm)** ([config documentation](https://docs.litellm.ai/docs/proxy/configs)) as an internal model gateway fixes all four issues behind one OpenAI-compatible base URL (`https://llm.internal.example/v1`). Every open-source harness — Aider, OpenCode, Cline, Roo Code, Goose, Continue.dev, and OpenHands — speaks that endpoint natively.

### 3.1 Production Tiered Routing Configuration

Instead of exposing raw provider model names (`claude-...`, `gpt-...`, `qwen3-...`), expose **capability tiers** (`code-fim`, `code-fast`, `code-worker`, `code-architect`). That indirection lets platform engineers upgrade underlying models or shift traffic between self-hosted vLLM and cloud providers with zero client reconfigurations.

```yaml
# /etc/litellm/config.yaml — Tiered routing with local vLLM + cloud fallbacks
model_list:
  # Tier 0: Sub-200ms inline autocomplete & FIM (local single GPU)
  - model_name: code-fim
    litellm_params:
      model: openai/Qwen/Qwen2.5-Coder-7B-Instruct
      api_base: http://vllm-fim.internal:8000/v1
      api_key: os.environ/LOCAL_VLLM_KEY
      timeout: 8

  # Tier 1: Routine edits, test writing, docstrings, boilerplate (local L40S / H100)
  - model_name: code-fast
    litellm_params:
      model: openai/Qwen/Qwen3-Coder-30B-A3B-Instruct
      api_base: http://vllm-coder.internal:8000/v1
      api_key: os.environ/LOCAL_VLLM_KEY
      rpm: 120
      timeout: 45
  - model_name: code-fast
    litellm_params:
      model: openai/mistralai/Devstral-Small-2505
      api_base: http://vllm-backup.internal:8000/v1
      api_key: os.environ/LOCAL_VLLM_KEY
      rpm: 90
      timeout: 45

  # Tier 2: Multi-file implementation & bug fixing (hosted open-weight or fast cloud)
  - model_name: code-worker
    litellm_params:
      model: deepseek/deepseek-chat
      api_key: os.environ/DEEPSEEK_API_KEY
      max_budget: 600.0
      budget_duration: 30d

  # Tier 3: Architecture planning, security audit, complex cross-repo refactors
  - model_name: code-architect
    litellm_params:
      model: anthropic/claude-sonnet-4-6
      api_key: os.environ/ANTHROPIC_API_KEY
  - model_name: code-architect
    litellm_params:
      model: openai/gpt-5
      api_key: os.environ/OPENAI_API_KEY

router_settings:
  routing_strategy: latency-based-routing
  num_retries: 2
  allowed_fails: 3
  cooldown_time: 60
  fallbacks:
    - {"code-fast": ["code-worker"]}
    - {"code-worker": ["code-architect"]}

litellm_settings:
  drop_params: true
  request_timeout: 120
  max_budget: 2500.0
  budget_duration: 30d
  callbacks: ["otel"]

general_settings:
  master_key: os.environ/LITELLM_MASTER_KEY
  database_url: os.environ/LITELLM_DATABASE_URL
  store_model_in_db: true
```

See [LiteLLM Routing Docs](https://docs.litellm.ai/docs/routing) and the companion guide [Model Routing & Token Economics: Frontier vs. Fast Tiers](https://blog.wikantik.com/agenticdev/entry/model-routing-token-economics-frontier-vs-fast-tiers) for detailed latency-weighted fallback tuning and prompt-caching economics.

### 3.2 Virtual Keys, Per-Team Budgets, and Production Failure Modes

LiteLLM enforces spend limits through PostgreSQL-backed **Virtual Keys** ([Virtual Keys documentation](https://docs.litellm.ai/docs/proxy/virtual_keys)). Each engineer, team, or CI repository receives a scoped virtual key instead of raw upstream credentials. Provisioning a daily-capped developer key takes one administrative call:

```bash
curl -sS -X POST "https://llm.internal.example/key/generate" \
  -H "Authorization: Bearer ${LITELLM_MASTER_KEY}" \
  -H "Content-Type: application/json" \
  -d '{
    "key_alias": "team-payments-ci-bot",
    "models": ["code-fast", "code-worker", "code-architect"],
    "max_budget": 25.0,
    "budget_duration": "1d",
    "tpm_limit": 120000,
    "rpm_limit": 60,
    "duration": "90d",
    "metadata": {
      "team": "payments-core",
      "workload": "ci-agent",
      "cost_center": "eng-platform"
    }
  }'
```

Three production failure modes require explicit hardening before rolling LiteLLM out to an entire engineering organization:

1. **Database-down fail-open risk:** LiteLLM tracks virtual key spend in PostgreSQL. If the database pool exhausts or crashes without strict fail-closed health probes, budget checks can stall or degrade. Run PostgreSQL with automated failover, keep connection pools bounded via PgBouncer, and configure readiness probes so proxy replicas stop accepting requests when database writes fail.
2. **Concurrent burst overshoot:** Spend updates flush asynchronously after each completion finishes. Ten parallel subagents firing 100K-token prompts simultaneously against a key with `\$1` remaining can all pass admission control before the first response records cost. Pair `max_budget` with tight `tpm_limit` and `rpm_limit` caps on every automated CI key to bound worst-case burst overshoot.
3. **Provider-specific parameter drift:** Different coding harnesses send slightly different fields (`reasoning_effort`, `cache_control`, `parallel_tool_calls`). Always enable `drop_params: true` under `litellm_settings` so fallback routing from Anthropic to OpenAI or local vLLM never fails with HTTP 400 unknown-parameter errors.

---

## 4. Self-Hosted Inference Engines and Open-Weight Coding Models

Self-hosting open-weight models gives teams predictable marginal token cost, guaranteed data residency, and zero third-party rate limits. Choosing the right runtime and model weights requires concrete memory and throughput math rather than leaderboard hype. For deep runtime deployment playbooks, pair this section with [Ollama Setup](OllamaSetup), [Production Local AI](ProductionLocalAI), and [Open Source LLMs](OpenSourceLLMs).

### 4.1 Open-Source Inference Engines Compared

Four open-source inference engines dominate self-hosted coding deployments:

- **[vLLM](https://github.com/vllm-project/vllm)** ([docs](https://docs.vllm.ai/en/latest/)): Standard production server for Linux GPUs. PagedAttention prevents KV-cache fragmentation, continuous batching boosts multi-user throughput, and `--enable-prefix-caching` slashes time-to-first-token (TTFT) across repeated multi-turn repository prompts.
- **[SGLang](https://github.com/sgl-project/sglang)**: Uses **RadixAttention** to share KV-cache prefixes in a radix tree across concurrent sessions. Parallel agents sharing identical `AGENTS.md` instructions and tool schemas gain high cache hit rates and fast TTFT.
- **[Ollama](https://github.com/ollama/ollama)**: Low-friction local daemon wrapping `llama.cpp` with an OCI-style model registry and OpenAI-compatible HTTP API. Best for individual developer laptops and offline fallback rather than high-concurrency team serving.
- **[llama.cpp](https://github.com/ggml-org/llama.cpp)**: Core C++/CUDA/Metal runtime for GGUF quantization. Excels on Apple Silicon unified memory, CPU+GPU offloading, and tight 24 GB VRAM budgets using `Q4_K_M` or `IQ4_XS` weights.

### 4.2 Leading 2025–2026 Open-Weight Coding Models

Open-weight coding models split cleanly into **single-GPU workhorses** (24B–32B total parameters) and **cluster-scale Mixture-of-Experts (MoE) flagships** (350B–671B total parameters, activating only 30B–37B parameters per token):

- **[Qwen3-Coder](https://qwenlm.github.io/blog/qwen3-coder/)** ([QwenLM/Qwen3-Coder](https://github.com/QwenLM/Qwen3-Coder)): Ships as flagship **`Qwen3-Coder-480B-A35B-Instruct`** (480B total / 35B active MoE, 256K native context) and compact **`Qwen3-Coder-30B-A3B-Instruct`** (30B total / 3B active MoE). Execution-driven RL training gives the 480B tier strong agentic issue repair, while the 30B-A3B tier runs fast on a single 24–48 GB GPU.
- **[Qwen2.5-Coder-32B-Instruct](https://huggingface.co/Qwen/Qwen2.5-Coder-32B-Instruct)**: Dependable dense Apache 2.0 model for single-GPU code generation and test scaffolding, alongside 7B and 14B siblings suited for sub-200 ms Tabby or Continue FIM completion.
- **[Mistral Devstral Small (24B)](https://mistral.ai/news/devstral/)** ([Hugging Face weights](https://huggingface.co/mistralai/Devstral-Small-2505)): Co-built by Mistral AI and All Hands AI under Apache 2.0 for OpenHands and SWE-agent scaffolds. It fits on a single RTX 4090 (4-bit) or L40S (FP8) and scored 46.8% on SWE-bench Verified at launch (with later iterations climbing further).
- **[DeepSeek-V3](https://github.com/deepseek-ai/DeepSeek-V3) and [DeepSeek-R1](https://github.com/deepseek-ai/DeepSeek-R1)**: 671B-total / 37B-active MoE models with Multi-Head Latent Attention (MLA) for compact KV caches. DeepSeek-R1 remains a strong open reasoning model for Aider's architect role and complex algorithmic debugging.
- **[GLM-4.5](https://github.com/zai-org/GLM-4.5)** (Z.ai): Open-weight MoE family tuned for agentic tool calling, hybrid thinking modes, and multi-file repository engineering across self-hosted clusters and open-weight API hosts.

### 4.3 VRAM, KV-Cache, and Throughput Math

Before buying or renting GPUs, calculate total GPU memory from three additive terms: model weights, concurrent KV cache, and CUDA activation overhead.

$$
\mathrm{VRAM}_{\mathrm{total}} = \underbrace{\frac{P \cdot b_w}{8}}_{\text{weights}} + \underbrace{B \cdot L \cdot 2 \cdot n_{\mathrm{layers}} \cdot n_{\mathrm{kv\_heads}} \cdot d_{\mathrm{head}} \cdot \frac{b_{\mathrm{kv}}}{8}}_{\text{KV cache}} + \mathrm{VRAM}_{\mathrm{overhead}}
$$

Here $P$ is total parameters and $b_w$ is bits per weight (16 for BF16, 8 for FP8, and roughly 4.5–4.8 effective bits for AWQ or `Q4_K_M`). The KV-cache term scales with concurrent sequences $B$, context length $L$, layers $n_{\mathrm{layers}}$, Grouped-Query Attention (GQA) KV heads $n_{\mathrm{kv\_heads}}$, head dimension $d_{\mathrm{head}}$, and KV precision $b_{\mathrm{kv}}$. Reserve roughly 2–4 GB in $\mathrm{VRAM}_{\mathrm{overhead}}$ for activations and CUDA graphs.

**Worked Example 1 (Single 48 GB L40S Serving `Qwen2.5-Coder-32B` in FP8):**
- Weights: $32.5 \times 10^9 \times 1\text{ byte} \approx 32.5\text{ GB}$.
- KV cache per token (64 layers, 8 GQA KV heads, $d_{\mathrm{head}} = 128$, FP8 KV cache = 1 byte): $2 \times 64 \times 8 \times 128 \times 1 = 131{,}072\text{ bytes} = 128\text{ KiB/token}$.
- For $B = 2$ concurrent 32,768-token coding sessions ($65{,}536$ total cached tokens): $65{,}536 \times 128\text{ KiB} = 8.0\text{ GiB}$.
- Adding 3.0 GB activation/graph overhead gives $\mathrm{VRAM}_{\mathrm{total}} \approx 43.5\text{ GB}$, fitting cleanly inside one 48 GB L40S GPU with zero offloading.

**Worked Example 2 (Why MoE Transforms Decode Latency):**
Token generation during autoregressive decoding is memory-bandwidth bound, not compute bound. Decode speed in tokens per second ($\mathrm{tok/s}$) scales inversely with **active** weights read per token:

$$
\mathrm{TPS}_{\mathrm{decode}} \approx \eta \cdot \frac{\mathrm{BW}_{\mathrm{HBM}}}{P_{\mathrm{active}} \cdot (b_w / 8)}
$$

where $\eta \approx 0.65$–$0.80$ is effective memory-bandwidth efficiency. On an L40S GPU ($\mathrm{BW}_{\mathrm{HBM}} = 864\text{ GB/s}$):
- A dense 32B model in FP8 reads 32 GB/token: $\mathrm{TPS} \approx 0.72 \times 864 / 32 \approx 19.4\text{ tok/s}$ for a single user.
- `Qwen3-Coder-30B-A3B` in FP8 holds 30 GB total in VRAM but reads only ~3.3 GB of active weights per token: $\mathrm{TPS} \approx 0.70 \times 864 / 3.3 \approx 183\text{ tok/s}$ — nearly an order of magnitude faster for interactive multi-file edits on the exact same GPU.

Figure 2 visualizes single-GPU VRAM footprints across quantization formats alongside the monthly cost crossover between pure frontier APIs, a LiteLLM hybrid single-GPU stack, and a dedicated 8xH100 MoE cluster.

![Two-panel quantitative chart showing VRAM requirements across BF16, FP8, and 4-bit quantization for four open-weight coding models versus 24 GB, 48 GB, and 80 GB GPUs on the left, and monthly cost crossover curves across pure frontier API, LiteLLM hybrid, and 8xH100 self-hosted clusters on the right](oss-model-vram-throughput.png)

*Figure 2: Left — Total VRAM needed (weights plus 32K FP8 KV cache and runtime buffers) for single-node open-weight coding models compared against 24 GB, 48 GB, and 80 GB GPUs. Right — Monthly cost curves as team token volume grows: a single L40S hybrid LiteLLM setup breaks even around 211M blended tokens/month (\$1,267/mo), whereas a dedicated 8xH100 MoE cluster (\$12,500/mo fixed floor) only pays off above ~2.1B tokens/month.*

### 4.4 Honest Caveats: When Local Weights Match Frontier APIs vs. When Hybrid Wins

Teams fail with local coding models when they expect a 4-bit 24B model on a laptop to match frontier reasoning on ambiguous cross-service architecture tasks. Be disciplined about where open weights excel and where frontier escalation still pays for itself:

- **Local 24B–32B models excel at:** Fill-in-the-middle autocomplete, writing unit and characterization tests against an existing pattern, boilerplate CRUD endpoints, docstring/type-annotation passes, mechanical API version upgrades, and summarizing CI failure logs. Here, local open weights deliver 90–98% of frontier quality at near-zero marginal cost and zero data egress.
- **Cluster-scale open MoE models (`Qwen3-Coder-480B`, `DeepSeek-V3`, `GLM-4.5`) excel at:** Multi-file bug fixing, structured refactoring, and privacy-sensitive enterprise work where code cannot leave dedicated VPCs or zero-retention open-weight hosts.
- **Frontier cloud APIs still win on:** Ambiguous greenfield design, subtle concurrency/memory-model bugs across unfamiliar codebases, long-horizon adversarial code review, and recovery when an agent gets stuck in a retry loop.

As Figure 2B demonstrates mathematically, **small and mid-sized teams (5 to 40 engineers) should almost never rent a dedicated 8xH100 node** (which costs roughly \$12,000–\$18,000/month in cloud reservations). Instead, run one owned or rented 48 GB GPU (~ \$950/month cloud, or ~ \$6,000–\$8,000 one-time CapEx on-prem) to absorb 70–80% of autocomplete and routine edit tokens locally, and route the hardest 20–30% through LiteLLM to frontier APIs or zero-retention open-weight endpoints.

---

## 5. Benchmarks, Real-World Team Deployments, and Rollout Blueprints

Public benchmarks measure capability under controlled lab harnesses, not your repository's build times, test flakiness, or domain conventions. Teams selecting an open-source stack should read three complementary benchmarks side by side before running internal trials:

1. **[SWE-bench Verified](https://www.swebench.com/)** ([Jimenez et al., 2023](https://arxiv.org/abs/2310.06770)): 500 human-validated real Python GitHub issues solved inside Docker containers. Useful for measuring end-to-end repository exploration and test-driven bug repair, though skewed toward Python libraries and potentially sensitive to training-corpus overlap.
2. **[Aider Polyglot Benchmark](https://aider.chat/docs/leaderboards/)**: 225 challenging Exercism exercises spanning C++, Go, Java, JavaScript, Python, and Rust. Directly evaluates how reliably a model produces valid multi-language code edits (search/replace blocks or unified diffs) without corrupting syntax or hallucinating APIs.
3. **[Terminal-Bench](https://www.tbench.ai/)**: Measures real shell-driven software engineering, environment debugging, compiler troubleshooting, and systems administration inside container sandboxes — exposing models that look strong on pure Python patches but crumble when fixing broken dependencies or Linux permissions.

### 5.1 Real-World Production Signal: Block's Goose Deployment

Block provided one of the clearest public enterprise case studies for an open-source coding agent stack. Rather than standardizing on a single closed IDE vendor, Block built **Goose** as a model-agnostic, MCP-native harness and rolled it out internally across engineering and technical teams. Internal tracking showed regular users saving roughly **8 to 10 hours per week** on multi-step engineering and operational tasks, contributing toward a company-wide goal of reclaiming 20% to 25% of manual effort. By contributing Goose to the Linux Foundation's Agentic AI Foundation alongside MCP and `AGENTS.md`, Block ensured its internal automation recipes remain portable regardless of which frontier or open-weight model leads next quarter.

### 5.2 Three-Tier Reference Blueprint for Engineering Teams

Rather than deploying every component on day one, stage your open-source coding agent rollout alongside the governance steps in [Small-Team Agentic Rollout: Shared Rules, Evals, and Budgets](https://blog.wikantik.com/agenticdev/entry/small-team-agentic-rollout-shared-rules-evals-budgets) and [Self-Hosted Agentic Project Management](SelfHostedAgenticProjectManagement):

| Team Size & Constraint | Harness Layer | Gateway & Budget | Inference Plane | Execution Sandbox |
| :--- | :--- | :--- | :--- | :--- |
| **1–5 Engineers (Zero Ops)** | OpenCode or Aider (CLI) + Continue.dev (IDE) | LiteLLM container + SQLite/Postgres + \$20/day key caps | Local Ollama (`Devstral-Small` / `Qwen3-Coder-30B-A3B`) + 2 cloud APIs | Git worktrees + Bubblewrap (`bwrap`) |
| **6–30 Engineers (Hybrid Value)** | OpenCode / Cline / Roo Code + Goose recipes + shared `AGENTS.md` | HA LiteLLM Proxy + Postgres virtual keys + OTel cost metrics | 1x–2x L40S running vLLM (`code-fim` + `code-fast`) + frontier escalation | Rootless Docker / gVisor (`runsc`) per CI/async task |
| **30+ Engineers or Air-Gapped** | Zed / Continue + Tabby server + OpenHands K8s issue runner | LiteLLM + SSO/RBAC + per-cost-center hard quotas | Multi-GPU vLLM/SGLang (`Qwen3-Coder-480B` or `DeepSeek-V3` FP8) | Firecracker / Kata microVMs + secret-free credential proxy |

To launch the middle tier in under a week:

1. **Commit a single `AGENTS.md` and MCP registry** to your core repositories so every developer client inherits the same build, lint, and test commands ([Harness Engineering for Teams](HarnessEngineeringForTeams)).
2. **Deploy LiteLLM behind internal TLS** with PostgreSQL, configure capability aliases (`code-fim`, `code-fast`, `code-worker`, `code-architect`), and issue per-developer virtual keys capped at \$15–\$30/day.
3. **Stand up one vLLM GPU node** serving `Qwen3-Coder-30B-A3B-Instruct` or `Devstral-Small-2505` with `--enable-prefix-caching`, pointing `code-fast` at it with automatic fallback to `code-worker`.
4. **Enforce execution isolation before unattended runs:** wrap local CLI harnesses in Bubblewrap and isolate OpenHands or CI workers in hardened containers or microVMs as detailed in [Agent Sandboxing and Execution Isolation](AgentSandboxingAndExecutionIsolation).
5. **Measure on your own repositories:** run a 2-week trial comparing merge lead time, CI flake rate, review burden, and blended spend per merged pull request before expanding GPU capacity.

---

## References

- **Open-Source Agent Repositories & Docs:** [Aider (Aider-AI/aider)](https://github.com/Aider-AI/aider), [OpenHands (OpenHands/OpenHands)](https://github.com/OpenHands/OpenHands), [OpenHands Docs](https://docs.openhands.dev/), [Cline (cline/cline)](https://github.com/cline/cline), [Roo Code (RooCodeInc/Roo-Code)](https://github.com/RooCodeInc/Roo-Code), [Goose (aaif-goose/goose)](https://github.com/aaif-goose/goose), [OpenCode (anomalyco/opencode)](https://github.com/anomalyco/opencode), [Continue.dev (continuedev/continue)](https://github.com/continuedev/continue), [SWE-agent (SWE-agent/SWE-agent)](https://github.com/SWE-agent/SWE-agent), [mini-SWE-agent](https://github.com/SWE-agent/mini-swe-agent), [Tabby (TabbyML/tabby)](https://github.com/TabbyML/tabby), [Zed (zed-industries/zed)](https://github.com/zed-industries/zed).
- **Standards & Foundations:** [Linux Foundation Agentic AI Foundation Announcement](https://www.linuxfoundation.org/press/linux-foundation-announces-the-formation-of-the-agentic-ai-foundation), [AAIF Home](https://aaif.io/), [AGENTS.md Specification](https://agents.md/), [Model Context Protocol Specification](https://modelcontextprotocol.io/specification/latest).
- **Gateway & Inference Engines:** [LiteLLM Proxy (BerriAI/litellm)](https://github.com/BerriAI/litellm), [LiteLLM Proxy Configs](https://docs.litellm.ai/docs/proxy/configs), [LiteLLM Virtual Keys](https://docs.litellm.ai/docs/proxy/virtual_keys), [vLLM (vllm-project/vllm)](https://github.com/vllm-project/vllm), [SGLang (sgl-project/sglang)](https://github.com/sgl-project/sglang), [Ollama (ollama/ollama)](https://github.com/ollama/ollama), [llama.cpp (ggml-org/llama.cpp)](https://github.com/ggml-org/llama.cpp).
- **Open-Weight Models & Benchmarks:** [Qwen3-Coder Technical Blog](https://qwenlm.github.io/blog/qwen3-coder/), [Qwen2.5-Coder-32B-Instruct](https://huggingface.co/Qwen/Qwen2.5-Coder-32B-Instruct), [Mistral Devstral Announcement](https://mistral.ai/news/devstral/), [DeepSeek-V3](https://github.com/deepseek-ai/DeepSeek-V3), [DeepSeek-R1](https://github.com/deepseek-ai/DeepSeek-R1), [GLM-4.5](https://github.com/zai-org/GLM-4.5), [SWE-bench Leaderboards](https://www.swebench.com/), [SWE-bench Paper (arXiv:2310.06770)](https://arxiv.org/abs/2310.06770), [SWE-agent Paper (arXiv:2405.15793)](https://arxiv.org/abs/2405.15793), [Aider Polyglot Leaderboards](https://aider.chat/docs/leaderboards/), [Terminal-Bench](https://www.tbench.ai/).

---

## See Also

- [AgenticCodingHub](AgenticCodingHub) — Master index for agentic coding workflows, harnesses, and team delivery
- [CodingAgentLandscape](CodingAgentLandscape) — Coding agent modalities across commercial and open-source tools
- [AgentSandboxingAndExecutionIsolation](AgentSandboxingAndExecutionIsolation) — Containers, Bubblewrap, gVisor, Firecracker microVMs, and secret-free proxies
- [HarnessEngineeringForTeams](HarnessEngineeringForTeams) — Shared guides, verification sensors, and team lifecycle controls
- [SelfHostedCiCdInstallAndAgenticCompute](SelfHostedCiCdInstallAndAgenticCompute) — Self-hosted Forgejo CI/CD installation and hardware sizing for agent teams
- [SelfHostedAgenticProjectManagement](SelfHostedAgenticProjectManagement) — Open-source agentic project management and software factory pilots
- [OllamaSetup](OllamaSetup) — Local Ollama VRAM tuning, systemd hardening, and GPU pass-through
- [ProductionLocalAI](ProductionLocalAI) — Production vLLM PagedAttention, FP8/AWQ quantization, and SLO monitoring
- [OpenSourceLLMs](OpenSourceLLMs) — Open-weight model families, licenses, and self-hosting economics
- [Model Routing & Token Economics: Frontier vs. Fast Tiers](https://blog.wikantik.com/agenticdev/entry/model-routing-token-economics-frontier-vs-fast-tiers) *(Blog deep dive)* — Cost math for multi-tier agent routing
- [Small-Team Agentic Rollout: Shared Rules, Evals, and Budgets](https://blog.wikantik.com/agenticdev/entry/small-team-agentic-rollout-shared-rules-evals-budgets) *(Blog guide)* — Phased governance for small engineering teams
