package com.billbot.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 每天（與啟動時）檢查銀行卡是否過了結帳日，自動產生該期帳單。 */
@Component
public class BankBillScheduler {

    private static final Logger log = LoggerFactory.getLogger(BankBillScheduler.class);

    private final BankService bank;

    public BankBillScheduler(BankService bank) {
        this.bank = bank;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        run();
    }

    @Scheduled(cron = "0 5 0 * * *", zone = "${billbot.zone:Asia/Taipei}")
    public void daily() {
        run();
    }

    private void run() {
        try {
            int created = bank.closeStatements();
            if (created > 0) log.info("已自動產生 {} 筆銀行卡帳單", created);
        } catch (RuntimeException e) {
            log.error("自動產生銀行卡帳單失敗", e);
        }
    }
}
