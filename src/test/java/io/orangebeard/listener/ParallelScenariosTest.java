package io.orangebeard.listener;

import io.cucumber.plugin.event.PickleStepTestStep;
import io.cucumber.plugin.event.Result;
import io.cucumber.plugin.event.Status;
import io.cucumber.plugin.event.Step;
import io.cucumber.plugin.event.TestCase;
import io.cucumber.plugin.event.TestCaseStarted;
import io.cucumber.plugin.event.TestStepFinished;
import io.cucumber.plugin.event.TestStepStarted;
import io.orangebeard.client.OrangebeardProperties;
import io.orangebeard.client.entity.log.Log;
import io.orangebeard.client.entity.step.FinishStep;
import io.orangebeard.client.entity.suite.StartSuite;
import io.orangebeard.client.entity.test.TestStatus;
import io.orangebeard.client.v3.OrangebeardAsyncV3Client;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Cucumber runs scenarios at the same time with --threads. Examples of an outline have the same name and steps. */
class ParallelScenariosTest {
    private static final UUID TEST_1 = UUID.randomUUID();
    private static final UUID TEST_2 = UUID.randomUUID();
    private static final UUID STEP_1 = UUID.randomUUID();
    private static final UUID STEP_2 = UUID.randomUUID();

    private final OrangebeardAsyncV3Client client = mock(OrangebeardAsyncV3Client.class);
    private final OrangebeardCucumberListener listener = new OrangebeardCucumberListener(mock(OrangebeardProperties.class), client);

    private static TestCase scenario() {
        TestCase testCase = mock(TestCase.class);
        when(testCase.getId()).thenReturn(UUID.randomUUID());
        when(testCase.getName()).thenReturn("the same scenario");
        when(testCase.getUri()).thenReturn(URI.create("file:features/a.feature"));
        return testCase;
    }

    private static PickleStepTestStep step() {
        Step step = mock(Step.class);
        when(step.getText()).thenReturn("the same step");
        PickleStepTestStep testStep = mock(PickleStepTestStep.class);
        when(testStep.getStep()).thenReturn(step);
        return testStep;
    }

    @Test
    void results_stay_with_their_own_scenario() {
        TestCase first = scenario();
        TestCase second = scenario();
        when(client.startSuite(any())).thenReturn(List.of(UUID.randomUUID()));
        when(client.startTest(any())).thenReturn(TEST_1, TEST_2);
        when(client.startStep(any())).thenReturn(STEP_1, STEP_2);
        AssertionError failure = new AssertionError("first failed");

        listener.startTestCase(new TestCaseStarted(Instant.now(), first));
        listener.startTestCase(new TestCaseStarted(Instant.now(), second));
        listener.startTestStep(new TestStepStarted(Instant.now(), first, step()));
        listener.startTestStep(new TestStepStarted(Instant.now(), second, step()));
        listener.finishTestStep(new TestStepFinished(Instant.now(), first, step(), new Result(Status.FAILED, Duration.ZERO, failure)));
        listener.finishTestStep(new TestStepFinished(Instant.now(), second, step(), new Result(Status.PASSED, Duration.ZERO, null)));

        ArgumentCaptor<FinishStep> finish = ArgumentCaptor.forClass(FinishStep.class);
        verify(client).finishStep(eq(STEP_1), finish.capture());
        assertThat(finish.getValue().getStatus()).isEqualTo(TestStatus.FAILED);
        verify(client).finishStep(eq(STEP_2), finish.capture());
        assertThat(finish.getValue().getStatus()).isEqualTo(TestStatus.PASSED);
        ArgumentCaptor<Log> log = ArgumentCaptor.forClass(Log.class);
        verify(client).log(log.capture());
        assertThat(log.getValue().getTestUUID()).isEqualTo(TEST_1);
        assertThat(log.getValue().getStepUUID()).isEqualTo(STEP_1);
    }

    @Test
    void a_feature_is_started_once() throws InterruptedException {
        int threads = 8;
        CountDownLatch together = new CountDownLatch(threads);
        when(client.startSuite(any(StartSuite.class))).thenAnswer(call -> {
            Thread.sleep(50);
            return List.of(UUID.randomUUID());
        });
        when(client.startTest(any())).thenAnswer(call -> UUID.randomUUID());
        List<TestCase> scenarios = java.util.stream.Stream.generate(ParallelScenariosTest::scenario).limit(threads).toList();
        ExecutorService pool = Executors.newFixedThreadPool(threads);

        for (TestCase scenario : scenarios) {
            pool.submit(() -> {
                together.countDown();
                together.await();
                listener.startTestCase(new TestCaseStarted(Instant.now(), scenario));
                return null;
            });
        }
        pool.shutdown();
        assertThat(pool.awaitTermination(20, TimeUnit.SECONDS)).isTrue();

        verify(client, times(1)).startSuite(any());
        verify(client, times(threads)).startTest(any());
    }
}
