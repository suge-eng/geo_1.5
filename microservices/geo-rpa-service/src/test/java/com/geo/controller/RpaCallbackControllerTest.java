package com.geo.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.geo.common.ResultCode;
import com.geo.entity.TaskResult;
import com.geo.mapper.TaskResultMapper;
import com.geo.service.AccountPoolService;
import com.geo.service.MinioService;
import com.geo.service.RpaWorkerDispatcherService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 回调幂等测试。
 *
 * 覆盖真实线上问题：worker 网络抖动会重复回调，或者旧任务的失败回调延迟到达。
 * 如果没有终态保护，一次迟到的 FAILED 会把已经 SUCCESS 的结果覆盖掉。
 */
class RpaCallbackControllerTest {

    private TaskResultMapper taskResultMapper;
    private RpaWorkerDispatcherService dispatcher;
    private RpaCallbackController controller;

    @BeforeEach
    void setUp() {
        taskResultMapper = mock(TaskResultMapper.class);
        dispatcher = mock(RpaWorkerDispatcherService.class);
        controller = new RpaCallbackController(
                mock(RestTemplate.class),
                mock(MinioService.class),
                taskResultMapper,
                dispatcher,
                mock(AccountPoolService.class),
                new ObjectMapper());
    }

    @Test
    @DisplayName("终态单元收到迟到回调时，不允许覆盖原状态")
    void duplicateCallbackDoesNotOverwriteTerminalStatus() {
        TaskResult existing = result("SUCCESS");
        when(taskResultMapper.selectList(any())).thenReturn(List.of(existing));

        Map<String, Object> request = Map.of(
                "taskNo", "T-1",
                "taskResultId", 10L,
                "aiPlatform", "doubao",
                "status", "FAILED",
                "errorMsg", "迟到的失败回调"
        );

        var response = controller.handleRpaCallback(request);

        assertEquals(ResultCode.SUCCESS.getCode(), response.getCode());
        assertEquals("SUCCESS", existing.getStatus());
        verify(taskResultMapper, never()).updateById(any());
        verify(dispatcher, never()).finish(any());
    }

    @Test
    @DisplayName("运行中的单元收到终态回调时，正常落库并清理租约")
    void firstTerminalCallbackIsPersisted() {
        TaskResult existing = result("RUNNING");
        when(taskResultMapper.selectList(any())).thenReturn(List.of(existing));

        Map<String, Object> request = Map.of(
                "taskNo", "T-1",
                "taskResultId", 10L,
                "aiPlatform", "doubao",
                "status", "SUCCESS",
                "answerText", "回答内容"
        );

        var response = controller.handleRpaCallback(request);

        assertEquals(ResultCode.SUCCESS.getCode(), response.getCode());
        assertEquals("SUCCESS", existing.getStatus());
        assertEquals("回答内容", existing.getAnswerText());
        verify(taskResultMapper).updateById(existing);
        verify(dispatcher).finish(10L);
    }

    private TaskResult result(String status) {
        TaskResult result = new TaskResult();
        result.setId(10L);
        result.setTaskId(1L);
        result.setTaskNo("T-1");
        result.setAiPlatform("doubao");
        result.setQuestionText("q");
        result.setStatus(status);
        return result;
    }
}
