package ru.mcs.mcpsql.bot;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ReminderJobTest {

    private record Sent(long chat, String html, List<List<TelegramApi.Button>> keyboard) {
    }

    private static final class FakeApi implements TelegramApi {
        final List<Sent> sent = new ArrayList<>();
        long failFor = -1;

        @Override
        public Updates getUpdates(long offset, int timeoutSeconds) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void sendMessage(long chatId, String html, List<List<Button>> keyboard) throws IOException {
            if (chatId == failFor) {
                throw new IOException("blocked by the user");
            }
            sent.add(new Sent(chatId, html, keyboard));
        }

        @Override
        public void answerCallback(String callbackId) {
        }
    }

    private static final class FakeService implements ServiceClient {
        List<Notice> due = new ArrayList<>();
        final List<Long> acked = new ArrayList<>();
        boolean down;

        @Override
        public List<Notice> notices() throws ServiceException {
            if (down) {
                throw new ServiceException(0, "UNAVAILABLE", "down");
            }
            return due;
        }

        @Override
        public void acknowledge(List<Long> keyIds) {
            acked.addAll(keyIds);
        }

        @Override
        public IssuedKey issueKey(long tgId, String scope, String ttl) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String extendRead(long tgId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Account account(long tgId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String language(long tgId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setLanguage(long tgId, String lang) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void deleteWorkspace(long tgId, String name) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ResetResult reset(long tgId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Stats stats() {
            throw new UnsupportedOperationException();
        }
    }

    private final FakeApi api = new FakeApi();
    private final FakeService service = new FakeService();
    private final ReminderJob job = new ReminderJob(api, service);

    private void twoNotices() {
        service.due = List.of(
                new ServiceClient.Notice(1, 100, "7d", "2026-12-15T10:00:00Z", "en"),
                new ServiceClient.Notice(2, 200, "1d", "2026-12-09T10:00:00Z", "ru"));
    }

    @Test
    void remindersGoOutInTheUsersLanguageWithAnExtendButton() {
        twoNotices();

        job.runOnce();

        assertThat(api.sent).hasSize(2);
        assertThat(api.sent.get(0).chat()).isEqualTo(100);
        assertThat(api.sent.get(0).html()).contains("runs out at", "2026-12-15 10:00 UTC");
        assertThat(api.sent.get(0).keyboard().get(0).get(0).data()).isEqualTo("extend");
        assertThat(api.sent.get(1).html()).contains("закончится", "2026-12-09 10:00 UTC");
        assertThat(service.acked).containsExactly(1L, 2L);
    }

    @Test
    void aFailedSendIsNotAcknowledgedSoItIsRetried() {
        twoNotices();
        api.failFor = 200;

        job.runOnce();

        assertThat(api.sent).hasSize(1);
        assertThat(service.acked).containsExactly(1L);
    }

    @Test
    void anUnavailableServiceSendsNothing() {
        twoNotices();
        service.down = true;

        job.runOnce();

        assertThat(api.sent).isEmpty();
        assertThat(service.acked).isEmpty();
    }
}