package com.billbot.bot;

/**
 * 按鈕的處理結果。
 *
 * @param toast 按鈕上方的小提示（null 表示不顯示）
 * @param alert true 時以對話框顯示 toast（用在錯誤）
 * @param edit  要把按鈕所在的訊息改成的內容（null 表示不改）
 * @param send  另外送出的新訊息（null 表示不送）
 */
public record CallbackResult(String toast, boolean alert, Reply edit, Reply send) {

    public static CallbackResult edit(Reply edit) {
        return new CallbackResult(null, false, edit, null);
    }

    public static CallbackResult edit(String toast, Reply edit) {
        return new CallbackResult(toast, false, edit, null);
    }

    public static CallbackResult send(Reply send) {
        return new CallbackResult(null, false, null, send);
    }

    public static CallbackResult error(String message) {
        return new CallbackResult(message, true, null, null);
    }
}
