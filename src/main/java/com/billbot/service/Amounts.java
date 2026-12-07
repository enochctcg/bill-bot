package com.billbot.service;

import java.math.BigDecimal;
import java.util.regex.Pattern;

public final class Amounts {

    private static final Pattern NUMBER = Pattern.compile("\\d{1,13}(\\.\\d{1,2})?");
    private static final Pattern GROUPED = Pattern.compile("\\d{1,3}(,\\d{3})+(\\.\\d{1,2})?");

    private Amounts() {
    }

    /** 解析正數金額，最多兩位小數，可含千分位逗號（1,000）。 */
    public static BigDecimal parsePositive(String text) {
        String s = text == null ? "" : text.trim();
        if (GROUPED.matcher(s).matches()) s = s.replace(",", "");
        if (!NUMBER.matcher(s).matches()) {
            throw new BotException("金額格式不正確：「" + text + "」，請輸入數字，例如 1000 或 99.5");
        }
        BigDecimal value = new BigDecimal(s);
        if (value.signum() <= 0) throw new BotException("金額必須大於 0");
        return value;
    }

    public static String format(BigDecimal amount) {
        if (amount == null) return "-";
        BigDecimal v = amount.stripTrailingZeros();
        if (v.scale() < 0) v = v.setScale(0);
        return String.format("%,." + v.scale() + "f", v);
    }
}
