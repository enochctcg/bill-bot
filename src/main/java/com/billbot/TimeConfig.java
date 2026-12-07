package com.billbot;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.ZoneId;

@Configuration
public class TimeConfig {

    /** 判斷「本月」「今天」「是否逾期」用的時區，預設台北。 */
    @Bean
    public Clock clock(@Value("${billbot.zone:Asia/Taipei}") String zone) {
        return Clock.system(ZoneId.of(zone));
    }
}
