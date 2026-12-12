---
canonical_id: 01KQ0P44S61S5AYQJVF4EBFAMM
title: 'Wikantik: Agent-Grade Technical Knowledge Wiki'
summary: 'A technical knowledge wiki for human reading and AI agent retrieval: {{wiki:articles|round=100}} articles on software, AI, math and engineering, with MCP tools.'
---
# Wikantik: Agent-Grade Technical Knowledge Wiki

**Wikantik is a technical wiki written to be read by people and queried by AI agents.** It holds {{wiki:articles|round=100}} articles on software, AI, mathematics and engineering. Articles are grouped into {{wiki:clusters}} topic clusters, and each cluster starts from a hub page that maps it.

### Three ways in

- **Read.** Pick a subject from the list below, search from the sidebar, or open the Page Graph there to see how pages link to each other.
- **Connect an agent.** The wiki serves its content over MCP: an agent can search it, pull cited passages for a question, and start a session with its project's context already assembled. The [Agent Cookbook](AgentCookbook) has the recipes, and [Hybrid Retrieval](HybridRetrieval) explains how search works.
- **See how it is built.** [About](About) gives the reasoning behind the platform, the [Wikantik Platform Hub](WikantikPlatformHub) covers its internals, and the [Simple Agility Stack Hub](SimpleAgilityStackHub) shows how it is used to coordinate work across several software projects. News and longer pieces are on the [Wikantik blog](https://blog.wikantik.com/wikantik/).

## Article Clusters

### Featured Technical Deep Dives

- [Bend Language (Bend 2): Proofs, LAWS & GPU Parallelism](BendLanguage) — Compile-time inductive proofs, LAWS invariants, and C/CUDA/Metal interaction-net execution vs HVM2
- [Google OR-Tools CP-SAT in Production](GoogleOrToolsInPractice) — Parallel portfolio workers, interval scheduling, warm starts, unsat-core debugging, and vehicle routing
- [Open-Source Coding Agent Stack](OpenSourceCodingAgentStack) — Vendor-neutral setup with Aider, OpenHands, Cline, Goose, LiteLLM budgets, and vLLM or Ollama models
- [Agentic Engineering Case Studies](AgenticEngineeringCaseStudies) — Production coding-agent deployments at Stripe, Uber, Airbnb, Google, Block, and Shopify with DORA and METR data
- [Vector Indexing Internals: HNSW, IVF & PQ](VectorIndexingInternals) — Graph construction, quantization memory math, pgvector 0.8 iterative filtered scans, and recall tuning
- [Open-Source Optimization Solvers: HiGHS, SCIP & CP-SAT](OpenSourceOptimizationSolvers) — Benchmarks, licensing (MIT/Apache 2.0), simplex vs branch-and-cut internals, and MathOpt integration
- [RDF Triple Stores Compared: Jena TDB2, GraphDB, Oxigraph & QLever](LinkedDataAndTripleStores) — SPO index layouts, SPARQL 1.2 query planning, SHACL validation, and MVCC storage compaction
- [History of Operations Research](HistoryOfOperationsResearch) — From Patrick Blackett's WWII Circus and Dantzig's 1947 simplex method to modern MILP and CP-SAT
- [Interval Trees: Overlap Search in O(log n + k)](IntervalTrees) — Centered vs max-augmented red-black interval trees with Python, Java, and Linux kernel rmap internals
- [Preventing Data Leakage with Scikit-Learn Pipelines](ScikitLearnPipelines) — Fold-isolated preprocessing with Pipeline, ColumnTransformer, TargetEncoder, and skops serialization

### AI & Machine Learning

- [Agentic AI](AgenticAiHub) — Agent architectures, tool protocols, memory and multi-agent orchestration
- [Agentic Coding](AgenticCodingHub) — Working with coding agents, from context and verification to guardrails
- [Generative AI](GenerativeAIHub) — How foundation models work, retrieval-augmented generation and alignment
- [AI Infrastructure](AIInfrastructureHub) — GPU clusters, inference serving, quantization and distributed training
- [Machine Learning](MLHub) — Classical and modern machine learning, from boosted trees to MLOps
- [Large Language Models Since 2020](LlmsSinceTwentyTwenty) — From GPT-3 to reasoning models and test-time compute
- [Generative AI Adoption Guide](GenerativeAiAdoptionGuide) — A practical route to using language models in real work
- [Embedded AI on Limited Hardware](EmbeddedAiOnLimitedHardware) — Running models on microcontrollers, edge devices and workstations

### Software Architecture & Computer Science

- [Software Architecture](ArchitectureHub) — Domain-driven design, event sourcing, CQRS and architectural trade-offs
- [Distributed Systems](DistributedSystemsHub) — Consensus, replication, clocks, sagas and fault tolerance
- [Software Engineering Practices](SoftwareEngineeringPracticesHub) — Trunk-based development, code review, testing and refactoring
- [Design Patterns](DesignPatternsHub) — The Gang-of-Four patterns, judged for modern code
- [Programming Languages](ProgrammingLanguagesHub) — C, Rust, Go, Java, Scala, Python, TypeScript, Bend and Lisp compared
- [Computer Science Foundations](ComputerScienceFoundationsHub) — Automata, grammars, compilers, operating systems and complexity
- [Data Structures & Algorithms](DataStructuresHub) — Trees, probabilistic structures, graph algorithms and amortized analysis
- [Java & the JVM](JavaHub) — Modern Java, virtual threads, garbage collection and JIT compilation
- [Frontend Engineering](FrontendDevelopmentHub) — Browser rendering, state management, server-side rendering and web performance
- [Web Services & APIs](WebServicesAndApisHub) — REST, GraphQL, gRPC, rate limiting, idempotency and schema evolution
- [Foundational Algorithms](FoundationalAlgorithmsForComputerScientists) — Sorting, shortest paths, network flow, dynamic programming and cryptographic primitives
- [Thirty Years of Distributed Computing](DistributedComputingEvolution) — From RPC and CORBA to service meshes and durable execution

### Cloud, DevOps, Security & Data

- [DevOps & Site Reliability](DevOpsAndSreHub) — Service-level objectives, deployment gates, observability and incident response
- [Cloud Platforms](CloudPlatformsHub) — AWS, GCP and Azure building blocks, networking, serverless and cost control
- [Security & Authentication](AuthenticationAndAuthorizationHub) — OAuth and OIDC, passkeys, zero trust and container isolation
- [Networking & Protocols](NetworkingHub) — TCP/IP, BGP, TLS 1.3, HTTP/3 and DNS
- [Data Engineering](DataEngineeringHub) — Batch and streaming pipelines, Kafka, lakehouses and dimensional modeling
- [Databases](DatabasePerformanceMonitoringHub) — Isolation levels, MVCC, query planning, connection pooling and partitioning
- [Linux for Windows Users](LinuxForWindowsUsers) — The filesystem, permissions, systemd, package managers and Bash

### Mathematics & Applied Engineering

- [Mathematics](MathematicsHub) — Linear algebra, calculus, probability, abstract algebra, topology and logic
- [Operations Research](OperationsResearchHub) — Linear and integer programming, routing, queuing and inventory models
- [Warehouse Automation](WarehouseAutomationHub) — Automated storage, mobile robots, warehouse software and sortation
- [Physics](PhysicsHub) — Mechanics, thermodynamics, differential geometry and relativity
- [Mathematical Foundations of Machine Learning](MathematicalFoundationsOfMachineLearning) — Matrix factorizations, automatic differentiation and optimization

### Finance, Leadership & Other Subjects

- [Quantitative Finance](QuantitativeFinanceResearchHub) — Machine learning in investment management, risk parity and factor investing
- [Engineering Leadership](EngineeringLeadershipHub) — Technical strategy, team structure, engineering metrics and governance
- [Programming Language Evolution](ProgrammingLanguageEvolution) — How languages changed from 1950 to 2026
- [Philosophy](PhilosophyHub) — Logic, epistemology of science, ethics, metaphysics and philosophy of mind
- [Mechanical Engineering](MechanicalEngineeringHub) — Bearings, gearing, fasteners, couplings, hydraulics and vibration
- [Materials Science](MaterialsScience) — Crystal structures, dislocations, phase diagrams and fracture mechanics
- [Life Sciences](LifeSciencesHub) — Bioprocess engineering and industrial microbiology

### Wikantik Platform & Agent Workflows

- [Wikantik Platform](WikantikPlatformHub) — What the platform does, from search and the Page Graph to its agent tools
- [System Architecture](WikantikArchitecture) — How the modules, storage and retrieval pipeline fit together
- [Platform Development](WikantikDevelopmentHub) — Current designs, decisions and release runbooks
- [Agent Cookbook](AgentCookbook) — Step-by-step runbooks for AI coding agents
- [Simple Agility Stack](SimpleAgilityStackHub) — How Wikantik and its sibling projects share contracts and coordinate
- [Hybrid Retrieval](HybridRetrieval) — Keyword and vector search combined, and how to operate it
- [Agent Session Briefings](ProjectContextSeparationDesign) — How an agent gets its project context at the start of a session
