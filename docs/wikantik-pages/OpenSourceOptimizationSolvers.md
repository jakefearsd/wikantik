---
related:
- OperationsResearchHub
- CommercialMipSolvers
- MipSolverBenchmarking
- PythonOptimizationModeling
- GoogleOrToolsInPractice
- LinearProgrammingFoundations
- IntegerAndCombinatorialOptimization
- MilpFormulationPatterns
- OptimizationModelsInProduction
date: '2026-12-06'
audience:
- humans
- agents
verified_at: '2026-11-23T20:46:16.534605557Z'
cluster: operations-research
title: 'Open-Source Optimization Solvers: HiGHS, SCIP, CBC, CP-SAT'
summary: 'Compare open-source LP and MIP solvers: HiGHS 1.16 (MIT), SCIP 10 (Apache
  2.0), CBC, GLPK, and CP-SAT with benchmarks, licenses, and MathOpt.'
type: article
status: active
tags:
- operations-research
- optimization
- solvers
- open-source
- milp
- linear-programming
- highs
- scip
canonical_id: 01KZFWKJGH1P6YCEYN823B5D2P
verified_by: seo-repair-2026-11
---
# Open-Source Optimization Solvers: HiGHS, SCIP, CBC, CP-SAT

For linear programming (LP) and mixed-integer linear programming (MILP), the open-source ecosystem has consolidated around five clear roles. **HiGHS** is the default starting point for general LP and MIP, **SCIP** is the extensible framework for MINLP and custom branch-and-price algorithms, **OR-Tools CP-SAT** owns discrete scheduling and combinatorial logic, **CBC** remains in legacy COIN-OR stacks, and **GLPK** serves mainly as a teaching tool.

This guide gives the verified release versions, license terms, Mittelmann benchmark standings, and architectural trade-offs of each engine, along with concrete criteria for when to upgrade to a [commercial solver](CommercialMipSolvers). For visual intuition on feasible regions, simplex vertices, and the sparse linear algebra inside every LP solve, see [Optimization Visually: Polygons, Simplex & Gradients](https://blog.wikantik.com/dothemath/entry/optimization-visually-feasible-polygons-simplex-and-gradients) and [Solving Ax = b: RREF, Rank & Nullspace Visually](https://blog.wikantik.com/dothemath/entry/solving-ax-b-gaussian-elimination-rref-rank-and-nullspace).

Watch the 3.5-minute visual comparison of HiGHS, SCIP, CP-SAT, and commercial MIP engines—covering MIPLIB 2017 benchmarks and how Simplex, Barrier, Presolve, Gomory cuts, and Branch-and-Cut close the optimality gap:

[{YouTube id='YXrfotbzag4' title='HiGHS vs SCIP vs Gurobi: Optimization Solvers and MIP Engines' uploaded='2026-12-05'}]()

## Open-Source Solver Selection Architecture

Choosing the right solver before writing constraints prevents months of painful rewrites. Use the decision tree below to route your problem by mathematical class, extensibility requirements, and gap tolerance.

```mermaid
flowchart TD
    Root["Start: Mathematical Optimization Model"] --> Q1{"Smooth nonlinear\ncontinuous NLP?"}
    Q1 -- "Yes" --> Ipopt["COIN-OR Ipopt\n(EPL-2.0 Interior Point)"]
    Q1 -- "No" --> Q2{"Discrete scheduling,\nintervals, or heavy logic?"}
    Q2 -- "Yes" --> CPSAT["Google OR-Tools CP-SAT\n(Apache 2.0 Portfolio)"]
    Q2 -- "No" --> Q3{"Need MINLP or custom\nbranch-and-price plugins?"}
    Q3 -- "Yes" --> SCIP["SCIP Optimization Suite\n(Apache 2.0 Extensible CIP)"]
    Q3 -- "No" --> HiGHS["HiGHS\n(MIT Default LP / MIP / QP)"]

    HiGHS --> Q4{"Gap unacceptable after\nformulation tightening?"}
    Q4 -- "Tighten first" --> Form["Tighten Big-M & Cuts\n(MILP Formulation Patterns)"]
    Q4 -- "Still stalled" --> Comm["Benchmark Commercial MIP\n(Gurobi / CPLEX / Xpress / COPT)"]
    Form --> Bench["Multi-Seed Protocol\n(MIP Solver Benchmarking)"]
    Bench --> Model["Wrap in Pyomo / PuLP /\nOR-Tools MathOpt"]

    click CPSAT "/wiki/GoogleOrToolsInPractice" "Google OR-Tools CP-SAT Guide"
    click Comm "/wiki/CommercialMipSolvers" "Commercial MIP Solvers"
    click Form "/wiki/MilpFormulationPatterns" "MILP Formulation Patterns"
    click Bench "/wiki/MipSolverBenchmarking" "MIP Solver Benchmarking"
    click Model "/wiki/PythonOptimizationModeling" "Python Optimization Modeling"
    click Root "/wiki/OperationsResearchHub" "Operations Research Hub"
```

## The Open-Source Solver Matrix

The table below reflects verified release versions and licenses across the major open-source optimization suites.

| Solver | Verified Version | License | Problem Classes | Core Architecture & Ecosystem |
| :--- | :--- | :--- | :--- | :--- |
| **[HiGHS](https://ergo-code.github.io/HiGHS/stable/)** | 1.16.0 (Nov 2026, [GitHub](https://github.com/ERGO-Code/HiGHS)) | **MIT** | LP (dual revised simplex, interior point `HiPO`, GPU first-order `cuPDLP-C`), MIP (branch-and-cut), convex QP | Zero third-party dependencies in C++; official Python (`highspy`), SciPy, PuLP 4, Pyomo, Julia JuMP, Rust, and C# bindings |
| **[SCIP](https://www.scipopt.org/)** | 10.1.0 (Sept 2026) | **Apache 2.0** (since 8.0.3; <=8.0.2 used ZIB Academic) | MILP, MINLP, constraint integer programming (CIP) | Modular plugin architecture (constraint handlers, pricers, branching rules, separators); pairs with SoPlex, PaPILO, GCG, and PySCIPOpt 6.3.0 (MIT) |
| **[OR-Tools CP-SAT](https://developers.google.com/optimization/cp/cp_solver)** | 9.15 (Jan 2026) | **Apache 2.0** | Integer and Boolean constraint models, scheduling, assignment | Parallel portfolio combining CDCL SAT, LP cuts, global propagators, and LNS; see [Google OR-Tools CP-SAT](GoogleOrToolsInPractice) |
| **[CBC](https://github.com/coin-or/Cbc)** | 2.10.13 (March 2026) | **EPL-2.0** | MILP (backed by CLP for LP) | Volunteer-maintained under COIN-OR; a 3.0 rewrite remains in preparation |
| **[GLPK](https://www.gnu.org/software/glpk/)** | 5.0 (Dec 2020) | **GPL-3.0** | Small LP, textbook MIP | Single-threaded C library with GMPL reader; no release in nearly six years |
| **Ipopt** (COIN-OR) | 3.14.x line | **EPL-2.0** | Smooth nonlinear programming (NLP) | Standard open-source interior-point NLP engine behind Pyomo and CasADi |

Mapping these engines by variable count and constraint structure clarifies where each solver holds a decisive edge before you invest weeks in modeling.

![Two-dimensional optimization solver sweet-spot map organizing GLPK, HiGHS, CBC, Commercial MIP, SCIP, OR-Tools CP-SAT, and Ipopt by problem scale and structural class.](oss-solver-scaling-map.png)

*Figure 1: Solver selection map across problem scale (decision variables) and mathematical structure, distinguishing open-source defaults (HiGHS, SCIP, CP-SAT, Ipopt) from the large-scale hard MILP region where commercial engines pay off.*

> **SCIP license note:** Older blog posts still describe SCIP as academic-only or claim the Apache 2.0 switch happened in version 9. The official [SCIP site](https://www.scipopt.org/) confirms that SCIP has been licensed under Apache 2.0 since **version 8.0.3**, removing all commercial licensing barriers for modern releases.

## Licensing Matrix for Commercial & Embedded Software

Before shipping an optimization engine inside a commercial SaaS product or an on-premise customer binary, legal teams scrutinize three properties: copyleft obligations, patent grants, and third-party transitive dependencies.

| License | Solvers | Commercial SaaS Allowed? | Static/Embedded Distribution | Key Legal Considerations |
| :--- | :--- | :--- | :--- | :--- |
| **MIT** | HiGHS, PySCIPOpt | Yes | Unrestricted (keep copyright notice) | Shortest permissive license; HiGHS also has zero mandatory third-party C++ dependencies |
| **Apache 2.0** | SCIP (>=8.0.3), OR-Tools CP-SAT, NVIDIA cuOpt | Yes | Unrestricted (keep notice + `NOTICE` file) | Includes an explicit patent grant and patent-retaliation clause favored by enterprise legal teams |
| **EPL-2.0** | CBC, CLP, Ipopt, python-mip | Yes | Allowed if unmodified; modified EPL source files must be shared | Weak copyleft (file-level, not viral across linking); watch out for third-party linear solvers (HSL/MUMPS) linked into Ipopt |
| **GPL-3.0** | GLPK | Yes (server-side only; no distribution) | **Copyleft**: shipping linked binaries requires GPL-compatible source disclosure | Avoid embedding GLPK inside proprietary desktop or on-premise software |

## HiGHS: The Default Open-Source LP and MIP Engine

Developed at the University of Edinburgh under the MIT license, **HiGHS** has reshaped open-source mathematical optimization. SciPy's [`scipy.optimize.milp`](https://docs.scipy.org/doc/scipy/reference/generated/scipy.optimize.milp.html) wraps HiGHS directly, PuLP 4 exposes it through `pulp.HiGHS` (`pip install pulp[highs]`), Pyomo ships the persistent `appsi_highs` bridge, and Google OR-Tools exposes it inside [MathOpt](https://developers.google.com/optimization/math_opt).

### 2025–2026 Benchmark Positioning on Mittelmann & MIPLIB 2017

Prof. Hans Mittelmann's [Benchmarks for Optimization Software](https://plato.asu.edu/bench.html) evaluate solvers on the standard [MIPLIB 2017](https://miplib.zib.de/) test set using **shifted geometric mean** solve time, which reduces distortion from tiny sub-second models while penalizing timeouts:

$$
\operatorname{SGM}_s(t_1, \dots, t_n) = \exp\!\left(\frac{1}{n}\sum_{i=1}^n \ln(\max(t_i, 1) + s)\right) - s
$$

with shift $s = 10$ seconds on standard MILP tables. On Mittelmann's MIPLIB 2017 MILP benchmark (20 November 2026; see [MIP Solver Benchmarking](MipSolverBenchmarking)), **HiGHS 1.16.0** solved **185 of 240** instances within the 2-hour limit with a shifted geometric mean of **434 s**, compared to **136 solved** for **SCIP 10.0.0** and **225 solved** for commercial **COPT** (commercial leaders Gurobi, CPLEX, and Xpress do not participate in that specific table).

Recent HiGHS releases (1.9 through 1.16) also broadened its LP solver arsenal beyond dual revised simplex:
- **Interior-point method (`HiPO`):** Modern regularized interior-point linear algebra that accelerates massive, dense, or degenerate LP blocks where simplex pivots stall.
- **GPU first-order LP (`cuPDLP-C`):** Runs Primal-Dual Hybrid Gradient (PDHG) on NVIDIA GPUs for multi-million-variable linear programs where sparse Cholesky factorizations run out of RAM.
- **Native multi-objective optimization:** Supports lexicographic and weighted multi-objective LP/MIP runs without custom wrapper loops.

### Calling HiGHS Directly via `highspy`

Calling `highspy` directly bypasses Python algebraic modeling overhead, which matters when rebuilding small models in tight loops or loading large NumPy sparse matrices:

```python
import highspy
import numpy as np

h = highspy.Highs()
h.setOptionValue("time_limit", 30.0)
h.setOptionValue("mip_rel_gap", 0.005)
h.setOptionValue("threads", 4)
h.setOptionValue("random_seed", 42)

inf = highspy.kHighsInf
# minimize 8*x0 + 10*x1 + 6*x2, x integer, x2 <= 1, with 2*x0 + 3*x1 + 5*x2 >= 12
h.addVars(3, np.array([0.0, 0.0, 0.0]), np.array([inf, inf, 1.0]))
h.changeColsIntegrality(
    3,
    np.array([0, 1, 2]),
    np.array([highspy.HighsVarType.kInteger] * 3),
)
h.changeColsCost(3, np.array([0, 1, 2]), np.array([8.0, 10.0, 6.0]))
h.addRow(12.0, inf, 3, np.array([0, 1, 2]), np.array([2.0, 3.0, 5.0]))
h.run()

info = h.getInfo()
print(h.modelStatusToString(h.getModelStatus()), info.objective_function_value, info.mip_gap)
```

For general production modeling, prefer an algebraic layer like Pyomo or PuLP unless build time dominates solve time (see [Python Optimization Modeling](PythonOptimizationModeling)). One practical limitation to watch: HiGHS has long-standing open feature requests for native indicator and SOS1 constraints ([issue 564](https://github.com/ERGO-Code/HiGHS/issues/564)), so derive sharp physical Big-M bounds instead (see [MILP Formulation Patterns](MilpFormulationPatterns)).

## SCIP: Extensible Constraint Integer Programming and MINLP

**SCIP** (Zuse Institute Berlin) models problems as *constraint integer programs* (CIP), blending linear MIP, constraint-programming logic, and nonlinear expressions (MINLP) inside one framework. The SCIP Optimization Suite bundles SCIP with **SoPlex** (exact and floating-point LP), **PaPILO** (parallel presolve), **GCG** (generic Dantzig-Wolfe column generation), and **UG** (parallel tree distribution). SCIP 9 and 10 added stronger symmetry breaking, upgraded signomial/quadratic expression handlers, new cut separators (such as Lagromory cuts), and native HiGHS LP-interface integration.

On plain MILP benchmarks, SCIP trails HiGHS in throughput. SCIP earns its place whenever you need capabilities standard black-box MIP solvers do not expose:
- **Mixed-integer nonlinear programming (MINLP):** Global optimization over bilinear products, quadratic constraints, and factorable nonlinear terms via spatial branch-and-bound.
- **Custom branch-and-price and lazy callbacks:** Registering domain-specific variable pricers, custom constraint handlers (such as lazy subtour elimination), or bespoke branching rules through C/C++ or `PySCIPOpt`.
- **Indicator and specialized constraints:** Native handling of indicator constraints, `and`/`or` logic, and nonlinear expressions without manual piecewise approximations.

Use SCIP for MINLP or algorithmic customization—not simply as a drop-in speed replacement for HiGHS on plain linear MILPs.

## CBC, CLP, Ipopt, and GLPK

### COIN-OR CBC, CLP, and Ipopt

**CBC** (Coin-or Branch and Cut, backed by **CLP** for LP) was the workhorse open-source MIP engine for two decades and remains actively patched (2.10.13 in March 2026). However, it is maintained by a small volunteer group, and HiGHS outperforms it decisively on modern multi-core hardware. Reflecting that shift, **PuLP 4.0** dropped its bundled CBC binary and removed `PULP_CBC_CMD`; users who still need CBC install it via `pip install pulp[cbc]` or system packages ([PuLP 4 migration guide](https://www.coin-or.org/pulp/guides/how_to_migrate_to_v4.html)).

Keep CBC only when maintaining legacy scripts tuned to its flags or relying on `python-mip` cut callbacks. Meanwhile, sibling COIN-OR projects stay indispensable in nonlinear optimization: **Ipopt** is the default open-source interior-point solver for smooth nonlinear problems (NLP), while **Bonmin** and **Couenne** handle convex and non-convex MINLP.

### GLPK

**GLPK 5.0** (December 2020) is a GNU project licensed under the GPL. It remains handy for classroom LPs and reading GNU MathProg (GMPL) files, but it is single-threaded, lacks modern MIP presolve and cutting planes, and introduces GPL distribution constraints. Start all new LP/MIP projects on HiGHS.

## Beyond MIP: CP-SAT, MiniZinc, and GPU First-Order LP

Algebraic branch-and-cut is not universally optimal:
- **Combinatorial & scheduling workloads:** **OR-Tools CP-SAT** avoids weak Big-M relaxations by pairing SAT clause learning with global interval propagators (`no_overlap`, `cumulative`). It swept the Fixed, Free, Parallel, and Local Search tracks in the [2025 MiniZinc Challenge](https://www.minizinc.org/challenge/2025/results/); see [Google OR-Tools CP-SAT](GoogleOrToolsInPractice) and [Constraint Programming](ConstraintProgramming).
- **Solver-neutral CP modeling:** **MiniZinc** compiles a single high-level constraint model to CP-SAT, Gecode, Chuffed, or MIP back ends for clean cross-solver experiments.
- **Pure Boolean / logical feasibility:** Dedicated SAT solvers (Kissat, CaDiCaL) and SMT solvers (Z3, cvc5) skip LP relaxations altogether.
- **Massive sparse LP on GPUs:** First-order primal-dual solvers—including HiGHS's `cuPDLP-C`, Google's PDLP inside OR-Tools, and Apache-2.0 **NVIDIA cuOpt**—solve multi-million-row LPs where classical simplex and barrier factorizations exhaust host memory. Benchmark them carefully when you need high-precision duals, since first-order methods converge to moderate tolerances (e.g., $10^{-4}$ to $10^{-6}$) faster than $10^{-9}$.

## Unified Solver Switching via MathOpt and Modeling Layers

Locking your business logic to a single solver's low-level C API makes future open-source-to-commercial upgrades expensive. Three clean abstraction layers let you benchmark HiGHS, SCIP, CP-SAT, and commercial Gurobi against the exact same model:

- **OR-Tools MathOpt:** Google's unified solver interface (`ortools.math_opt.python.mathopt`) swaps GLOP, PDLP, HiGHS, SCIP, CP-SAT, and Gurobi by changing one enum (`SolverType.HIGHS` vs. `SolverType.GSCIP` vs. `SolverType.GUROBI`).
- **Pyomo (`appsi_highs`, `scip`, `gurobi_persistent`):** Enterprise-grade algebraic layer supporting LP, MILP, and nonlinear models with persistent in-memory re-solves.
- **PuLP 4 (`pulp.HiGHS`, `pulp.SCIP_PY`, `pulp.GUROBI`):** Minimal-boilerplate Python layer for linear and mixed-integer models.

See [Python Optimization Modeling](PythonOptimizationModeling) for side-by-side code and build-time overhead benchmarks.

## When to Upgrade to a Commercial Solver

Commercial MIP engines (Gurobi, CPLEX, FICO Xpress, COPT) charge significant annual licenses (often \$10,000–\$50,000+ depending on cores and deployment tier), so migrating should be an empirical business decision—never a reflex:

1. **Tighten the formulation first.** Replacing a loose $M = 10^7$ with tight per-constraint bounds or disaggregated inequalities routinely yields a 10x–100x speedup for free ([MILP Formulation Patterns](MilpFormulationPatterns)).
2. **Run a multi-seed benchmark.** Test 20 to 50 real production instances across 3 to 5 random seeds under identical hardware, thread counts, and time limits ([MIP Solver Benchmarking](MipSolverBenchmarking)).
3. **Quantify the gap value.** Compute the annual revenue or cost impact of closing the remaining optimality gap (for instance, `0.4%` on a \$20M annual freight budget equals \$80,000/year) plus engineering hours spent nursing workarounds.

If HiGHS or CP-SAT already closes your gap to `<0.2%` well inside your SLA—or if you ship software to hundreds of customer edge servers where per-node commercial licensing is prohibitive—stay open source.

## Production Failure Modes to Guard Against

- **Big-M leakage and ill-conditioning.** With a typical integrality tolerance of $\epsilon_{\text{int}} = 10^{-5}$, a binary sitting at $y = 10^{-5}$ inside $x \leq M y$ with $M = 10^8$ leaks $x = 1{,}000$ units of uncharged flow! Keep matrix coefficients within roughly six orders of magnitude (rescale dollars to thousands of dollars) and derive tight per-row bounds.
- **Row-order and seed variability.** Permuting constraint order or changing `random_seed` can shift MIP solve times by 2x–5x. Never judge a solver change on a single run; break symmetry deliberately once.
- **Branch-and-bound OOM kills.** On hard instances with stagnant dual bounds, the open-node queue can consume all container RAM before the time limit expires. Always configure a wall-clock limit, a target `mip_rel_gap`, and explicit memory/node caps, and handle non-optimal return codes gracefully ([Running Optimization Models in Production](OptimizationModelsInProduction)).

## Frequently Asked Questions

### What is the best open-source MIP solver?

**HiGHS** is the strongest general-purpose open-source LP and MIP solver, solving 185 of 240 MIPLIB 2017 benchmark instances in Mittelmann's 2-hour table (versus 136 for SCIP 10.0.0). Pick **SCIP** when you need MINLP or custom branch-and-price plugins, and **OR-Tools CP-SAT** for discrete scheduling and logic-heavy models.

### Is SCIP free for commercial use?

Yes. SCIP transitioned from the ZIB Academic License to the permissive **Apache 2.0** license starting with version **8.0.3** (and remains Apache 2.0 across SCIP 9 and 10).

### Is HiGHS free for commercial use?

Yes. HiGHS is released under the **MIT license** with no mandatory third-party dependencies, making it safe for both SaaS and embedded proprietary binaries.

### Should I still use CBC?

Only if an existing production stack already depends on CBC flags or `python-mip` callbacks. Although CBC 2.10.13 (March 2026) is still maintained, HiGHS is faster, better supported across Python libraries, and the default choice for new projects.

### Is GLPK still maintained?

GLPK's latest release is version 5.0 from December 2020. It is single-threaded and GPL-licensed; migrate new models to HiGHS.

### Should I pick HiGHS or OR-Tools CP-SAT?

Pick **HiGHS** for continuous variables, dual prices, blending, and network flows with tight LP relaxations. Pick **CP-SAT** for integer scheduling, shift rostering, assignment, and heavy logical constraints.

## See Also

- [Operations Research Hub](OperationsResearchHub)
- [Commercial MIP Solvers](CommercialMipSolvers): Gurobi, CPLEX, Xpress, and COPT compared
- [MIP Solver Benchmarking](MipSolverBenchmarking): MIPLIB 2017, Mittelmann tables, and multi-seed testing
- [Python Optimization Modeling](PythonOptimizationModeling): Pyomo, PuLP, CVXPY, linopy, and `highspy`
- [Google OR-Tools CP-SAT](GoogleOrToolsInPractice): interval scheduling, LNS portfolios, MathOpt, and routing
- [Linear Programming Foundations](LinearProgrammingFoundations) and [Integer and Combinatorial Optimization](IntegerAndCombinatorialOptimization)
- [MILP Formulation Patterns](MilpFormulationPatterns) and [Running Optimization Models in Production](OptimizationModelsInProduction)

## References

1. [HiGHS Official Documentation](https://ergo-code.github.io/HiGHS/stable/) and [HiGHS GitHub Repository](https://github.com/ERGO-Code/HiGHS): MIT license, simplex/IPM/PDLP solvers, version 1.16.0.
2. [SCIP Optimization Suite](https://www.scipopt.org/): version 10.1.0, Apache 2.0 licensing statement (since 8.0.3), and MINLP capabilities.
3. [COIN-OR Cbc](https://github.com/coin-or/Cbc): EPL-2.0 license and release 2.10.13.
4. [GNU GLPK](https://www.gnu.org/software/glpk/): GPL license and version 5.0 status.
5. [Mittelmann Benchmarks for Optimization Software](https://plato.asu.edu/bench.html) and [MIPLIB 2017](https://miplib.zib.de/).
6. [OR-Tools MathOpt](https://developers.google.com/optimization/math_opt) and [CP-SAT Solver Guide](https://developers.google.com/optimization/cp/cp_solver).
7. [highspy on PyPI](https://pypi.org/project/highspy/): official Python bindings for HiGHS.
8. [Optimization Visually: Polygons, Simplex & Gradients](https://blog.wikantik.com/dothemath/entry/optimization-visually-feasible-polygons-simplex-and-gradients), Do the Math.
9. [Solving Ax = b: RREF, Rank & Nullspace Visually](https://blog.wikantik.com/dothemath/entry/solving-ax-b-gaussian-elimination-rref-rank-and-nullspace), Do the Math.

**Cluster Hub:** [Operations Research Hub](OperationsResearchHub)
