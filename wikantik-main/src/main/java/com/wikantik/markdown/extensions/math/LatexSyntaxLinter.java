/*
    Licensed to the Apache Software Foundation (ASF) under one
    or more contributor license agreements.  See the NOTICE file
    distributed with this work for additional information
    regarding copyright ownership.  The ASF licenses this file
    to you under the Apache License, Version 2.0 (the
    "License"); you may not use this file except in compliance
    with the License.  You may obtain a copy of the License at

       http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing,
    software distributed under the License is distributed on an
    "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
    KIND, either express or implied.  See the License for the
    specific language governing permissions and limitations
    under the License.
 */
package com.wikantik.markdown.extensions.math;

import com.wikantik.api.frontmatter.schema.Severity;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Validates a single LaTeX expression using probe-validated rules from {@link LatexRules}.
 *
 * <p>ERROR rules (block save): unbalancedBraces, leftRightMismatch, beginEndMismatch, emptyScript,
 * doubleScript.
 *
 * <p>WARNING rules (savable, still reported): ampOutsideEnv, sqrtBadOptional, fracArity,
 * unknownCommand.
 */
public class LatexSyntaxLinter {

    private static final Pattern COMMAND = Pattern.compile("\\\\([a-zA-Z]+)");

    /** One independent check: a predicate over the expression plus the violation it reports. */
    private record Rule(Predicate<String> fails, String code, Severity severity, String message) {}

    /**
     * Rules in report order: ERRORs first, then WARNINGs. The order is the order violations are listed in, so
     * append rather than reorder. The checks are independent; each can fire on the same expression.
     */
    private static final List<Rule> RULES = List.of(
            // --- ERROR rules ---
            new Rule(LatexRules::unbalancedBraces, "math.syntax.unbalancedBraces", Severity.ERROR,
                    "Unbalanced { } braces — add or remove a brace to fix."),
            new Rule(LatexRules::leftRightMismatch, "math.syntax.leftRight", Severity.ERROR,
                    "\\left without a matching \\right (or vice versa) — every \\left delimiter needs a paired \\right."),
            new Rule(LatexRules::beginEndMismatch, "math.syntax.beginEnd", Severity.ERROR,
                    "\\begin{…} / \\end{…} environments do not match — check environment names and nesting."),
            new Rule(LatexRules::emptyScript, "math.syntax.emptyScript", Severity.ERROR,
                    "^ or _ with no argument — use ^ {} for an empty superscript or supply the argument."),
            new Rule(LatexRules::doubleScript, "math.syntax.doubleScript", Severity.ERROR,
                    "Double superscript or subscript (e.g. x^a^b) — wrap the first script in braces: x^{a^b}."),
            // --- WARNING rules ---
            new Rule(LatexRules::ampOutsideEnv, "math.syntax.ampOutsideEnv", Severity.WARNING,
                    "& used outside a \\begin{…}…\\end{…} environment — wrap in align, matrix, etc."),
            new Rule(LatexRules::sqrtBadOptional, "math.syntax.sqrtBadOptional", Severity.WARNING,
                    "\\sqrt[ without a matching ] — close the optional degree argument before the radicand."),
            new Rule(LatexRules::fracArity, "math.syntax.fracArity", Severity.WARNING,
                    "\\frac requires exactly two brace arguments {numerator}{denominator}."));

    public List<MathViolation> lint(final String latex) {
        final List<MathViolation> out = new ArrayList<>();
        if (latex == null || latex.isBlank()) { return out; }
        final MathSourceRange whole = new MathSourceRange(0, latex.length(), 1, 1, 1, latex.length() + 1);

        for (final Rule rule : RULES) {
            if (rule.fails().test(latex)) {
                out.add(new MathViolation(rule.code(), rule.severity(), rule.message(), whole));
            }
        }
        lintUnknownCommand(latex, whole, out);
        return out;
    }

    /** Last, and at most once per expression: the first command outside {@link LatexRules#KNOWN_COMMANDS}. */
    private static void lintUnknownCommand(final String latex, final MathSourceRange whole,
                                           final List<MathViolation> out) {
        final Matcher m = COMMAND.matcher(latex);
        while (m.find()) {
            if (!LatexRules.KNOWN_COMMANDS.contains(m.group(1))) {
                out.add(new MathViolation("math.syntax.unknownCommand", Severity.WARNING,
                        "Unknown/unsupported command \\" + m.group(1) + " — check the KaTeX supported functions list.", whole));
                break;
            }
        }
    }
}
