package com.billbot.service;

import com.billbot.domain.EntryChange;

import java.math.BigDecimal;

/** 對一筆金額的編輯：+ 增加、- 減少、= 直接設定。 */
public record Adjustment(Op op, BigDecimal value) {

    public enum Op {
        ADD("+", EntryChange.Type.ADD),
        SUBTRACT("-", EntryChange.Type.SUBTRACT),
        SET("=", EntryChange.Type.SET);

        final String symbol;
        final EntryChange.Type changeType;

        Op(String symbol, EntryChange.Type changeType) {
            this.symbol = symbol;
            this.changeType = changeType;
        }
    }

    public BigDecimal apply(BigDecimal current) {
        return switch (op) {
            case ADD -> current.add(value);
            case SUBTRACT -> current.subtract(value);
            case SET -> value;
        };
    }

    /** 解析 "+200"、"-100"、"=1500"、"1500"(視為 =)。允許千分位逗號。 */
    public static Adjustment parse(String text) {
        if (text == null || text.isBlank()) {
            throw new BotException("請輸入要調整的金額，例如 +200、-100 或 =1500");
        }
        String s = text.replace(" ", "");
        Op op = Op.SET;
        char first = s.charAt(0);
        if (first == '+') op = Op.ADD;
        else if (first == '-') op = Op.SUBTRACT;
        if (first == '+' || first == '-' || first == '=') s = s.substring(1);
        return new Adjustment(op, Amounts.parsePositive(s));
    }
}
