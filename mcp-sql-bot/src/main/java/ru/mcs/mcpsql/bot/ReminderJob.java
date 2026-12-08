package ru.mcs.mcpsql.bot;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Tells users that their read key is about to run out; the server decides who is due. */
@Component
public class ReminderJob {

    private static final Logger LOG = LoggerFactory.getLogger(ReminderJob.class);

    private final TelegramApi api;
    private final ServiceClient service;

    public ReminderJob(TelegramApi api, ServiceClient service) {
        this.api = api;
        this.service = service;
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 30_000)
    public void run() {
        try {
            runOnce();
        } catch (RuntimeException e) {
            LOG.warn("reminder pass failed: {}", e.toString());
        }
    }

    void runOnce() {
        List<ServiceClient.Notice> due;
        try {
            due = service.notices();
        } catch (ServiceException e) {
            LOG.debug("cannot read reminders: {}", e.getMessage());
            return;
        }
        List<Long> sent = new ArrayList<>();
        for (ServiceClient.Notice notice : due) {
            Messages m = Messages.of(notice.lang());
            try {
                api.sendMessage(notice.tgId(), m.reminder(notice),
                        List.of(List.of(new TelegramApi.Button(m.btnExtendNow(), "extend"))));
                sent.add(notice.keyId());
            } catch (IOException e) {
                LOG.warn("cannot send a reminder for key {}: {}", notice.keyId(), e.getMessage());
            }
        }
        try {
            service.acknowledge(sent);
        } catch (ServiceException e) {
            LOG.warn("cannot acknowledge reminders: {}", e.getMessage());
        }
    }
}