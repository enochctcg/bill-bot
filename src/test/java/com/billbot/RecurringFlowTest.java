package com.billbot;

import com.billbot.bot.*;
import com.billbot.bot.Reply.Button;
import com.billbot.domain.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 🔁 週期性支出：設定一次，每個月自動產生未轉帳項目。 */
@SpringBootTest
class RecurringFlowTest {

    static final long GROUP = -400L;
    static final long ALICE = 1L;
    static final long BOB = 2L;
    static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyy/MM");

    @Autowired CommandHandler commands;
    @Autowired CallbackHandler callbacks;
    @Autowired RecurringRepository recurrings;
    @Autowired EntryRepository entries;
    @Autowired EntryChangeRepository changes;
    @Autowired MemberRepository members;

    @BeforeEach
    @AfterEach
    void clean() {
        recurrings.deleteAll(); // 其他測試不會清這張表，結束時也要清
        changes.deleteAll();
        entries.deleteAll();
        members.deleteAll();
    }

    private List<Entry> generated() {
        return entries.findAll().stream().filter(e -> e.getRecurringId() != null && !e.isDeleted())
                .sorted(Comparator.comparing(Entry::getBillingMonth)).toList();
    }

    @Test
    void addEditAndDeleteRecurring() {
        YearMonth now = YearMonth.now(ZoneId.of("Asia/Taipei"));

        // 首頁有按鈕
        Reply home = say(ALICE, "/menu");
        assertThat(data(home)).contains("rc");
        assertThat(home.keyboard().get(home.keyboard().size() - 1)).extracting(Button::text)
                .containsExactly("🔁 週期性支出", "➕ 新增單筆支付");

        Reply empty = press(ALICE, "rc").edit();
        assertThat(empty.text()).startsWith("〔F1〕").contains("還沒有週期性支出");
        assertThat(data(empty)).containsExactly("ask:rec", "menu");

        // 新增：產生本月與下月的未轉帳項目，屬於設定的人
        Reply prompt = press(ALICE, "ask:rec").send();
        assertThat(prompt.text()).startsWith(RecurringHandler.ADD_PROMPT);
        Reply added = reply(ALICE, "房租 19000 31", prompt.text());
        assertThat(added.text()).contains("✅ 已新增週期性支出「房租」", "• <b>房租</b>　<b>19,000</b>・每月 31 號・");
        List<Entry> gen = generated();
        assertThat(gen).hasSize(2);
        assertThat(gen).allMatch(e -> e.getOwnerId() == ALICE && !e.isPaid() && e.getNote().equals("房租"));
        assertThat(gen.get(0).getBillingMonth()).isEqualTo(now.atDay(1));
        assertThat(gen.get(0).getDueDate()).isEqualTo(now.atEndOfMonth()); // 沒有 31 號的月份用月底
        assertThat(gen.get(1).getBillingMonth()).isEqualTo(now.plusMonths(1).atDay(1));
        long id = recurrings.findAll().get(0).getId();

        // 首頁剩餘應繳看得到本月與下月
        assertThat(say(BOB, "/menu").text()).contains("本月 " + MONTH.format(now) + "　<b>19,000</b>",
                "下月 " + MONTH.format(now.plusMonths(1)) + "　<b>19,000</b>");

        // 再開畫面不會重複產生
        press(BOB, "rc");
        assertThat(generated()).hasSize(2);

        // 修改：本月起未轉帳的跟著改；已轉帳的不動
        commands.handle(msg(BOB, "/paid " + gen.get(0).getId(), null));
        Reply editPrompt = press(BOB, "ask:re:" + id).send();
        assertThat(editPrompt.text()).contains("目前：房租 19000 31");
        Reply edited = reply(BOB, "房租 20000 5", editPrompt.text());
        assertThat(edited.text()).contains("✏️ 已修改週期性支出「房租」", "<b>20,000</b>・每月 5 號");
        gen = generated();
        assertThat(gen.get(0).getAmount()).isEqualByComparingTo("19000");
        assertThat(gen.get(1).getAmount()).isEqualByComparingTo("20000");
        assertThat(gen.get(1).getDueDate()).isEqualTo(now.plusMonths(1).atDay(5));

        // 格式錯誤會提示
        assertThat(reply(BOB, "房租", editPrompt.text()).text()).contains("⚠️", "房租 19000 5");

        // 刪除：下月未轉帳的一起刪，本月（已轉帳）保留
        Reply confirm = press(BOB, "rd:" + id).edit();
        assertThat(data(confirm)).containsExactly("rdx:" + id, "rc");
        Reply deleted = press(BOB, "rdx:" + id).edit();
        assertThat(deleted.text()).contains("🗑 已刪除週期性支出「房租」", "還沒有週期性支出");
        assertThat(generated()).hasSize(1).first().matches(Entry::isPaid);
        assertThat(press(BOB, "rd:" + id).alert()).isTrue();
    }

    @Test
    void manuallyDeletedMonthIsNotRegenerated() {
        Reply prompt = press(ALICE, "ask:rec").send();
        reply(ALICE, "房貸 30000 10", prompt.text());
        Entry next = generated().get(1);
        say(BOB, "/del " + next.getId());
        press(BOB, "rc");
        say(BOB, "/menu");
        assertThat(generated()).hasSize(1);
    }

    @Test
    void fixedCommandOpensList() {
        assertThat(say(BOB, "/fixed").text()).startsWith("〔F1〕🔁 <b>週期性支出</b>");
    }

    private static String name(long user) {
        return user == ALICE ? "alice" : "bob";
    }

    private IncomingMessage msg(long user, String text, String botText) {
        String n = name(user);
        return new IncomingMessage(GROUP, "supergroup", user, n, n.toUpperCase().charAt(0) + n.substring(1),
                text, botText == null ? null : 999L, botText == null ? null : "BillBot", null, botText != null, botText);
    }

    private Reply say(long user, String text) {
        return reply(user, text, null);
    }

    private Reply reply(long user, String text, String botText) {
        Reply r = commands.handle(msg(user, text, botText)).orElse(null);
        if (r != null) assertValidButtons(r);
        return r;
    }

    private CallbackResult press(long user, String data) {
        String n = name(user);
        CallbackResult r = callbacks.handle(new CallbackEvent(GROUP, 50L, user, n, n.toUpperCase().charAt(0) + n.substring(1), data));
        if (r.edit() != null) assertValidButtons(r.edit());
        if (r.send() != null) assertValidButtons(r.send());
        return r;
    }

    private static List<String> data(Reply r) {
        return r.keyboard().stream().flatMap(List::stream).map(Button::data).toList();
    }

    private static void assertValidButtons(Reply r) {
        if (r.keyboard() == null) return;
        r.keyboard().stream().flatMap(List::stream).forEach(b ->
                assertThat(b.data().getBytes(StandardCharsets.UTF_8).length).isBetween(1, 64));
    }
}
