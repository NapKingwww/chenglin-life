package com.hmdp;

import com.hmdp.entity.VoucherOrder;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.service.impl.VoucherOrderServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 不启动 Spring/后台消费者，专门验证失败不能 ACK、事务结果必须实际落库。 */
class VoucherOrderConsumerTest {
    private VoucherOrderServiceImpl service;
    private VoucherOrderMapper mapper;
    private IVoucherOrderService transactionProxy;
    private RLock lock;
    private StreamOperations<String, Object, Object> streams;
    private VoucherOrder order;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setup() {
        service = new VoucherOrderServiceImpl();
        mapper = mock(VoucherOrderMapper.class);
        transactionProxy = mock(IVoucherOrderService.class);
        RedissonClient redisson = mock(RedissonClient.class);
        lock = mock(RLock.class);
        when(redisson.getLock(anyString())).thenReturn(lock);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        streams = mock(StreamOperations.class);
        doReturn(streams).when(redis).opsForStream();
        ReflectionTestUtils.setField(service, "baseMapper", mapper);
        ReflectionTestUtils.setField(service, "proxy", transactionProxy);
        ReflectionTestUtils.setField(service, "redissonClient", redisson);
        ReflectionTestUtils.setField(service, "stringRedisTemplate", redis);
        order = new VoucherOrder();
        order.setId(700000001L);
        order.setUserId(7L);
        order.setVoucherId(700001L);
    }

    private MapRecord<String, String, String> record() {
        Map<String, String> value = new LinkedHashMap<>();
        value.put("id", order.getId().toString());
        value.put("userId", order.getUserId().toString());
        value.put("voucherId", order.getVoucherId().toString());
        return StreamRecords.newRecord().ofMap(value).withStreamKey("stream.orders")
                .withId(RecordId.of("1000-0"));
    }

    @Test
    void lockContentionMustNotAcknowledgeMessage() {
        when(lock.tryLock()).thenReturn(false);
        ReflectionTestUtils.invokeMethod(service, "processOrderRecord", record());
        verify(streams, never()).acknowledge(anyString(), anyString(), any(RecordId.class));
        verify(transactionProxy, never()).createVoucherOrder(any());
        verify(lock, never()).unlock();
    }

    @Test
    void missingPersistedOrderMustNotAcknowledgeMessage() {
        when(lock.tryLock()).thenReturn(true);
        when(mapper.selectById(any())).thenReturn(null);
        ReflectionTestUtils.invokeMethod(service, "processOrderRecord", record());
        verify(transactionProxy).createVoucherOrder(any(VoucherOrder.class));
        verify(streams, never()).acknowledge(anyString(), anyString(), any(RecordId.class));
        verify(lock).unlock();
    }

    @Test
    void duplicatePersistedOrderIsAcknowledgedWithoutCreatingAgain() {
        when(lock.tryLock()).thenReturn(true);
        when(mapper.selectById(any())).thenReturn(order);
        ReflectionTestUtils.invokeMethod(service, "processOrderRecord", record());
        verify(transactionProxy, never()).createVoucherOrder(any());
        verify(streams).acknowledge("stream.orders", "g1", RecordId.of("1000-0"));
        verify(lock).unlock();
    }
}
