/*
 * Solo - A small and beautiful blogging system written in Java.
 * Copyright (c) 2010-present, b3log.org
 *
 * Solo is licensed under Mulan PSL v2.
 * You can use this software according to the terms and conditions of the Mulan PSL v2.
 * You may obtain a copy of Mulan PSL v2 at:
 *         http://license.coscl.org.cn/MulanPSL2
 * THIS SOFTWARE IS PROVIDED ON AN "AS IS" BASIS, WITHOUT WARRANTIES OF ANY KIND, EITHER EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO NON-INFRINGEMENT, MERCHANTABILITY OR FIT FOR A PARTICULAR PURPOSE.
 * See the Mulan PSL v2 for more details.
 */
package org.b3log.solo.service;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.b3log.latke.ioc.Inject;
import org.b3log.latke.service.annotation.Service;
import org.b3log.latke.util.Stopwatchs;
import org.b3log.solo.util.Solos;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Cron management service.
 *
 * @author <a href="http://88250.b3log.org">Liang Ding</a>
 * @version 1.0.0.7, Sep 9, 2021
 * @since 2.9.7
 */
@Service
public class CronMgmtService {

    /**
     * Logger.
     */
    private static final Logger LOGGER = LogManager.getLogger(CronMgmtService.class);

    /**
     * Cron thread pool.
     */
    private static final ScheduledExecutorService SCHEDULED_EXECUTOR_SERVICE = Executors.newScheduledThreadPool(1);

    /**
     * Initial delay before the first article statistics sync after startup.
     */
    private static final long STAT_SYNC_INITIAL_DELAY_MS = 1000L * 60 * 5;

    /**
     * Whether {@link #start()} has been called.
     */
    private volatile boolean started;

    /**
     * Generation of the article statistics sync schedule, used to cancel stale schedules.
     */
    private final AtomicLong statSyncGeneration = new AtomicLong();

    /**
     * Future of the article statistics sync task.
     */
    private ScheduledFuture<?> statSyncFuture;

    /**
     * User query service.
     */
    @Inject
    private UserQueryService userQueryService;

    /**
     * Article management service.
     */
    @Inject
    private ArticleMgmtService articleMgmtService;

    /**
     * Option query service.
     */
    @Inject
    private OptionQueryService optionQueryService;

    /**
     * Export service.
     */
    @Inject
    private ExportService exportService;

    /**
     * User management service.
     */
    @Inject
    private UserMgmtService userMgmtService;

    /**
     * Article statistics service.
     */
    @Inject
    private ArticleStatService articleStatService;

    /**
     * Start all cron tasks.
     */
    public void start() {
        long delay = 10000;

        SCHEDULED_EXECUTOR_SERVICE.scheduleAtFixedRate(() -> {
            try {
                StatisticMgmtService.removeExpiredOnlineVisitor();
            } catch (final Exception e) {
                LOGGER.log(Level.ERROR, "Executes cron failed", e);
            } finally {
                Stopwatchs.release();
            }
        }, delay, 1000 * 60 * 10, TimeUnit.MILLISECONDS);
        delay += 2000;

        SCHEDULED_EXECUTOR_SERVICE.scheduleAtFixedRate(() -> {
            try {
                Solos.reloadBlacklistIPs();
                articleMgmtService.updateArticlesRandomValue(20);
            } catch (final Exception e) {
                LOGGER.log(Level.ERROR, "Executes cron failed", e);
            } finally {
                Stopwatchs.release();
            }
        }, delay, 1000 * 60 * 60, TimeUnit.MILLISECONDS);
        delay += 2000;

        SCHEDULED_EXECUTOR_SERVICE.scheduleAtFixedRate(() -> {
            try {
                articleMgmtService.refreshGitHub();
                userMgmtService.refreshUSite();
                exportService.exportLianDi();
                exportService.exportGitHub();
            } catch (final Exception e) {
                LOGGER.log(Level.ERROR, "Executes cron failed", e);
            } finally {
                Stopwatchs.release();
            }
        }, delay, 1000 * 60 * 60 * 24, TimeUnit.MILLISECONDS);
        delay += 2000;

        started = true;
        rescheduleStatSync();
    }

    /**
     * Reschedules the ld246 article statistics sync task according to the admin configured interval.
     * <p>
     * The interval is stored in the preference option {@code statSyncIntervalMinutes} (0 disables the scheduled
     * sync). Called on startup and whenever the preference is updated.
     * </p>
     */
    public synchronized void rescheduleStatSync() {
        final long generation = statSyncGeneration.incrementAndGet();
        if (null != statSyncFuture) {
            statSyncFuture.cancel(false);
            statSyncFuture = null;
        }
        if (!started) {
            return;
        }

        final int minutes = articleStatService.getSyncIntervalMinutes();
        if (minutes <= 0) {
            LOGGER.log(Level.INFO, "Article statistics ld246 sync is disabled");
            return;
        }
        final long intervalMs = minutes * 60_000L;
        final long delayMs = Math.min(intervalMs, STAT_SYNC_INITIAL_DELAY_MS);
        LOGGER.log(Level.INFO, "Schedules article statistics ld246 sync [intervalMinutes=" + minutes + ", delayMs=" + delayMs + "]");
        scheduleStatSync(generation, delayMs);
    }

    private synchronized void scheduleStatSync(final long generation, final long delayMs) {
        if (generation != statSyncGeneration.get()) {
            return;
        }
        statSyncFuture = SCHEDULED_EXECUTOR_SERVICE.schedule(() -> {
            try {
                if (generation != statSyncGeneration.get()) {
                    return;
                }
                articleStatService.syncFromLdCounts();
            } catch (final Exception e) {
                LOGGER.log(Level.ERROR, "Executes cron failed", e);
            } finally {
                Stopwatchs.release();
            }

            if (generation != statSyncGeneration.get()) {
                return;
            }
            final int minutes = articleStatService.getSyncIntervalMinutes();
            if (minutes <= 0) {
                return;
            }
            scheduleStatSync(generation, minutes * 60_000L);
        }, delayMs, TimeUnit.MILLISECONDS);
    }

    /**
     * Stop all cron tasks.
     */
    public void stop() {
        started = false;
        synchronized (this) {
            statSyncGeneration.incrementAndGet();
            if (null != statSyncFuture) {
                statSyncFuture.cancel(false);
                statSyncFuture = null;
            }
        }
        SCHEDULED_EXECUTOR_SERVICE.shutdown();
    }
}
