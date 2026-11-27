package coral.repair;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

import coral.worker.StageFailure;

/** The H1 harness: a stand-in for Gemini that returns canned answers in order and records every request. */
public class FakeRepairModel implements RepairModel {

    public record Request(String instructions, String text) {
        public boolean isPatchRequest() {
            return instructions.contains("patch step");
        }
    }

    private final Deque<Object> answers = new ArrayDeque<>();
    public final List<Request> requests = new ArrayList<>();

    /** Queues answers: a String is returned as the model's text; a RuntimeException is thrown. */
    public synchronized FakeRepairModel then(Object... next) {
        answers.addAll(List.of(next));
        return this;
    }

    public synchronized void reset() {
        answers.clear();
        requests.clear();
    }

    public synchronized long patchRequests() {
        return requests.stream().filter(Request::isPatchRequest).count();
    }

    public synchronized Request lastPatchRequest() {
        return requests.stream().filter(Request::isPatchRequest).reduce((a, b) -> b).orElseThrow();
    }

    @Override
    public boolean configured() {
        return true;
    }

    @Override
    public String name() {
        return "fake-gemini";
    }

    @Override
    public synchronized String generateJson(String instructions, String request, Map<String, Object> schema, Duration timeLimit) {
        requests.add(new Request(instructions, request));
        Object next = answers.poll();
        if (next == null) {
            throw new StageFailure("fake model has no answer queued");
        }
        if (next instanceof RuntimeException e) {
            throw e;
        }
        return (String) next;
    }
}
