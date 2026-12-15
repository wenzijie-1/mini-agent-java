package com.example.miniagent.tool;

import com.example.miniagent.domain.ToolResult;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 计算器工具：手写递归下降解析器，不依赖 eval / ScriptEngine / 第三方表达式库。
 * 文法（优先级由低到高）：
 *   expression := term (('+' | '-') term)*
 *   term       := unary (('*' | '/') unary)*
 *   unary      := ('+' | '-') unary | power
 *   power      := primary ('^' unary)?          // 右结合，如 2^3^2 = 2^(3^2)
 *   primary    := NUMBER | '(' expression ')'
 */
public class CalculatorTool implements Tool {

    /** 非整数结果的保留小数位，用于抹掉 0.1+0.2 这类浮点尾差。 */
    private static final int SCALE = 10;

    @Override
    public String name() {
        return "calculator";
    }

    @Override
    public String description() {
        return "计算数学表达式，支持 + - * / ( ) 和幂运算";
    }

    @Override
    public Map<String, Object> parametersSchema() {
        // ---- 属性：expression ----
        Map<String, Object> expressionProp = new LinkedHashMap<>();
        expressionProp.put("type", "string");
        expressionProp.put("description", "要计算的数学表达式");

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("expression", expressionProp);

        // ---- 顶层 Schema ----
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("required", List.of("expression"));
        return schema;
    }

    @Override
    public ToolResult execute(Map<String, Object> arguments) throws ToolException {
        long start = System.currentTimeMillis();

        Object raw = (arguments == null) ? null : arguments.get("expression");
        if (raw == null || String.valueOf(raw).isBlank()) {
            throw new ToolException("参数 expression 不能为空");
        }

        String expression = String.valueOf(raw);
        String normalized = normalize(expression);

        List<Token> tokens = tokenize(normalized);
        Parser parser = new Parser(tokens, normalized);
        double value = parser.parseExpression();
        parser.expectEnd();

        String output = format(value);
        return ToolResult.ok(output, System.currentTimeMillis() - start);
    }

    // ==================== 词法分析 ====================

    private enum TokenType { NUMBER, OP, LPAREN, RPAREN }

    private record Token(TokenType type, String text, double number, int pos) { }

    /** 中文/全角输入归一化：让"（12+8）×3"这类输入也能算，而不是直接报非法字符。 */
    private static String normalize(String expression) {
        StringBuilder sb = new StringBuilder(expression.length());
        for (char c : expression.toCharArray()) {
            switch (c) {
                case '（' -> sb.append('(');
                case '）' -> sb.append(')');
                case '＋' -> sb.append('+');
                case '－', '—', '−' -> sb.append('-');
                case '×', '＊' -> sb.append('*');
                case '÷', '／' -> sb.append('/');
                case '＾' -> sb.append('^');
                case '．' -> sb.append('.');
                case '　' -> sb.append(' ');
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    private List<Token> tokenize(String expression) {
        List<Token> tokens = new ArrayList<>();
        int i = 0;
        int n = expression.length();

        while (i < n) {
            char c = expression.charAt(i);

            if (Character.isWhitespace(c)) {
                i++;
                continue;
            }

            // 数字（含小数）
            if (Character.isDigit(c) || c == '.') {
                int start = i;
                boolean dotSeen = false;
                while (i < n && (Character.isDigit(expression.charAt(i)) || expression.charAt(i) == '.')) {
                    if (expression.charAt(i) == '.') {
                        if (dotSeen) {
                            throw new ToolException("数字中出现多个小数点（位置 " + i + "）：" + expression);
                        }
                        dotSeen = true;
                    }
                    i++;
                }
                String numText = expression.substring(start, i);
                if (".".equals(numText)) {
                    throw new ToolException("非法数字 '.'（位置 " + start + "）：" + expression);
                }
                double value;
                try {
                    value = Double.parseDouble(numText);
                } catch (NumberFormatException e) {
                    throw new ToolException("非法数字：" + numText, e);
                }
                tokens.add(new Token(TokenType.NUMBER, numText, value, start));
                continue;
            }

            if (c == '+' || c == '-' || c == '*' || c == '/' || c == '^') {
                tokens.add(new Token(TokenType.OP, String.valueOf(c), 0d, i));
                i++;
                continue;
            }
            if (c == '(') {
                tokens.add(new Token(TokenType.LPAREN, "(", 0d, i));
                i++;
                continue;
            }
            if (c == ')') {
                tokens.add(new Token(TokenType.RPAREN, ")", 0d, i));
                i++;
                continue;
            }

            throw new ToolException("表达式中包含非法字符 '" + c + "'（位置 " + i + "）：" + expression);
        }

        if (tokens.isEmpty()) {
            throw new ToolException("表达式不能为空");
        }
        return tokens;
    }

    // ==================== 语法分析 ====================

    private static final class Parser {

        private final List<Token> tokens;
        private final String expression;
        private int pos = 0;

        Parser(List<Token> tokens, String expression) {
            this.tokens = tokens;
            this.expression = expression;
        }

        double parseExpression() {
            double value = parseTerm();
            while (true) {
                Token t = peek();
                if (t != null && t.type() == TokenType.OP && ("+".equals(t.text()) || "-".equals(t.text()))) {
                    next();
                    double rhs = parseTerm();
                    value = "+".equals(t.text()) ? value + rhs : value - rhs;
                } else {
                    return value;
                }
            }
        }

        double parseTerm() {
            double value = parseUnary();
            while (true) {
                Token t = peek();
                if (t != null && t.type() == TokenType.OP && ("*".equals(t.text()) || "/".equals(t.text()))) {
                    next();
                    double rhs = parseUnary();
                    if ("*".equals(t.text())) {
                        value = value * rhs;
                    } else {
                        if (rhs == 0d) {
                            throw new ToolException("除以零：" + expression);
                        }
                        value = value / rhs;
                    }
                } else {
                    return value;
                }
            }
        }

        double parseUnary() {
            Token t = peek();
            if (t != null && t.type() == TokenType.OP && ("-".equals(t.text()) || "+".equals(t.text()))) {
                next();
                double v = parseUnary();
                return "-".equals(t.text()) ? -v : v;
            }
            return parsePower();
        }

        double parsePower() {
            double base = parsePrimary();
            Token t = peek();
            if (t != null && t.type() == TokenType.OP && "^".equals(t.text())) {
                next();
                double exponent = parseUnary(); // 右结合，且支持 2^-1
                return Math.pow(base, exponent);
            }
            return base;
        }

        double parsePrimary() {
            Token t = next();
            if (t == null) {
                throw new ToolException("表达式不完整，末尾缺少数字或括号：" + expression);
            }
            if (t.type() == TokenType.NUMBER) {
                return t.number();
            }
            if (t.type() == TokenType.LPAREN) {
                double value = parseExpression();
                Token close = next();
                if (close == null || close.type() != TokenType.RPAREN) {
                    throw new ToolException("括号不匹配，缺少右括号 ')'：" + expression);
                }
                return value;
            }
            if (t.type() == TokenType.RPAREN) {
                throw new ToolException("括号不匹配，多余的右括号 ')'（位置 " + t.pos() + "）：" + expression);
            }
            throw new ToolException("无法解析的运算符 '" + t.text() + "'（位置 " + t.pos() + "）：" + expression);
        }

        void expectEnd() {
            Token t = peek();
            if (t != null) {
                throw new ToolException("表达式存在多余内容 '" + t.text() + "'（位置 " + t.pos() + "）：" + expression);
            }
        }

        private Token peek() {
            return pos < tokens.size() ? tokens.get(pos) : null;
        }

        private Token next() {
            return pos < tokens.size() ? tokens.get(pos++) : null;
        }
    }

    // ==================== 结果格式化 ====================

    /** 整数结果输出 "60"，非整数输出 "3.5"（最多 10 位小数，去掉多余零）。 */
    private String format(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            throw new ToolException("计算结果不是有限数值（可能溢出或幂运算无意义）");
        }
        if (value == Math.rint(value) && Math.abs(value) <= 9.007199254740992E15d) {
            return String.valueOf((long) value);
        }
        BigDecimal bd = BigDecimal.valueOf(value)
                .setScale(SCALE, RoundingMode.HALF_UP)
                .stripTrailingZeros();
        return bd.toPlainString();
    }
}