package org.javaup;

import org.javaup.core.RedisKeyManage;
import org.javaup.core.SpringUtil;
import org.javaup.dto.Result;
import org.javaup.entity.Shop;
import org.javaup.handler.BloomFilterHandler;
import org.javaup.handler.BloomFilterHandlerFactory;
import org.javaup.mapper.ShopMapper;
import org.javaup.redis.RedisCache;
import org.javaup.redis.RedisKeyBuild;
import org.javaup.service.impl.ShopServiceImpl;
import org.javaup.servicelock.LockType;
import org.javaup.util.ServiceLockTool;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

import static org.javaup.constant.Constant.BLOOM_FILTER_HANDLER_SHOP;
import static org.javaup.constant.Constant.PREFIX_DISTINCTION_NAME;
import static org.javaup.utils.RedisConstants.LOCK_SHOP_KEY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ShopCacheRebuildConcurrencyTest {

    private static final long SHOP_ID = 998877665544L;
    private static final int THREAD_COUNT = 32;

    private ShopServiceImpl shopService;
    private ShopMapper shopMapper;
    private RedisCache redisCache;
    private BloomFilterHandler bloomFilter;
    private Map<RedisKeyBuild, Object> cacheValues;
    private AtomicInteger selectByIdCount;

    @BeforeEach
    void setUp() {
        initSpringUtilForRedisKeys();

        shopMapper = mock(ShopMapper.class);
        redisCache = mock(RedisCache.class);
        BloomFilterHandlerFactory bloomFilterHandlerFactory = mock(BloomFilterHandlerFactory.class);
        bloomFilter = mock(BloomFilterHandler.class);
        ServiceLockTool serviceLockTool = mock(ServiceLockTool.class);
        cacheValues = new ConcurrentHashMap<>();
        selectByIdCount = new AtomicInteger();

        shopService = new ShopServiceImpl();
        ReflectionTestUtils.setField(shopService, "baseMapper", shopMapper);
        ReflectionTestUtils.setField(shopService, "redisCache", redisCache);
        ReflectionTestUtils.setField(shopService, "bloomFilterHandlerFactory", bloomFilterHandlerFactory);
        ReflectionTestUtils.setField(shopService, "serviceLockTool", serviceLockTool);

        when(bloomFilterHandlerFactory.get(BLOOM_FILTER_HANDLER_SHOP)).thenReturn(bloomFilter);
        when(bloomFilter.contains(String.valueOf(SHOP_ID))).thenReturn(true);

        when(redisCache.get(any(RedisKeyBuild.class), eq(Shop.class)))
                .thenAnswer(invocation -> cacheValues.get(invocation.getArgument(0)));
        when(redisCache.hasKey(any(RedisKeyBuild.class)))
                .thenAnswer(invocation -> cacheValues.containsKey(invocation.getArgument(0)));
        doAnswer(invocation -> {
            cacheValues.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(redisCache).set(any(RedisKeyBuild.class), any(), anyLong(), any(TimeUnit.class));

        RLock lock = mock(RLock.class);
        ReentrantLock realLock = new ReentrantLock();
        doAnswer(invocation -> {
            realLock.lock();
            return null;
        }).when(lock).lock();
        doAnswer(invocation -> {
            realLock.unlock();
            return null;
        }).when(lock).unlock();
        when(serviceLockTool.getLock(
                eq(LockType.Reentrant), eq(LOCK_SHOP_KEY), any(String[].class)))
                .thenReturn(lock);
    }

    @Test
    void concurrentCacheRebuildShouldQueryDatabaseOnlyOnce() throws Exception {
        Shop databaseShop = createShop(SHOP_ID, "并发重建测试商户");
        when(shopMapper.selectById(SHOP_ID)).thenAnswer(invocation -> {
            selectByIdCount.incrementAndGet();
            Thread.sleep(200);
            return databaseShop;
        });

        RedisKeyBuild shopCacheKey =
                RedisKeyBuild.createRedisKey(RedisKeyManage.CACHE_SHOP_KEY, SHOP_ID);
        RedisKeyBuild shopNullCacheKey =
                RedisKeyBuild.createRedisKey(RedisKeyManage.CACHE_SHOP_KEY_NULL, SHOP_ID);
        assertFalse(cacheValues.containsKey(shopCacheKey), "测试前不能预热普通商户缓存");
        assertFalse(cacheValues.containsKey(shopNullCacheKey), "测试前不能预热空值缓存");

        ExecutorService executor = Executors.newFixedThreadPool(THREAD_COUNT);
        CountDownLatch ready = new CountDownLatch(THREAD_COUNT);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Result<Shop>>> futures = new ArrayList<>(THREAD_COUNT);

        try {
            for (int i = 0; i < THREAD_COUNT; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("并发测试未能同时启动");
                    }
                    return shopService.queryById(SHOP_ID);
                }));
            }

            assertTrue(ready.await(5, TimeUnit.SECONDS), "工作线程未在限定时间内就绪");
            start.countDown();

            for (Future<Result<Shop>> future : futures) {
                Result<Shop> result = future.get(10, TimeUnit.SECONDS);
                assertTrue(result.getSuccess());
                assertNotNull(result.getData());
                assertEquals(SHOP_ID, result.getData().getId());
            }
        } finally {
            start.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }

        assertEquals(1, selectByIdCount.get(), "并发重建时只允许查询一次数据库");
        assertTrue(cacheValues.containsKey(shopCacheKey), "重建后应写回商户缓存");
    }

    @Test
    void bloomFilterRejectedShopShouldNotQueryDatabase() {
        long unknownShopId = 887766554433L;
        when(bloomFilter.contains(String.valueOf(unknownShopId))).thenReturn(false);

        assertThrows(RuntimeException.class, () -> shopService.queryById(unknownShopId));

        verify(shopMapper, never()).selectById(anyLong());
        assertEquals(0, selectByIdCount.get());
    }

    @Test
    void cacheHitShouldNotQueryDatabase() {
        Shop cachedShop = createShop(SHOP_ID, "缓存命中商户");
        RedisKeyBuild shopCacheKey =
                RedisKeyBuild.createRedisKey(RedisKeyManage.CACHE_SHOP_KEY, SHOP_ID);
        cacheValues.put(shopCacheKey, cachedShop);

        Result<Shop> result = shopService.queryById(SHOP_ID);

        assertTrue(result.getSuccess());
        assertEquals(SHOP_ID, result.getData().getId());
        verify(shopMapper, never()).selectById(anyLong());
        assertEquals(0, selectByIdCount.get());
    }

    private static Shop createShop(long id, String name) {
        Shop shop = new Shop();
        shop.setId(id);
        shop.setName(name);
        return shop;
    }

    private static void initSpringUtilForRedisKeys() {
        ConfigurableApplicationContext applicationContext =
                mock(ConfigurableApplicationContext.class);
        ConfigurableEnvironment environment = mock(ConfigurableEnvironment.class);
        when(applicationContext.getEnvironment()).thenReturn(environment);
        when(environment.getProperty(eq(PREFIX_DISTINCTION_NAME), eq("hmdp")))
                .thenReturn("hmdp-w2-3-unit-test");
        new SpringUtil().initialize(applicationContext);
    }
}
