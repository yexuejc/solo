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

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.b3log.latke.Latkes;
import org.b3log.latke.ioc.Inject;
import org.b3log.latke.ioc.Singleton;
import org.b3log.latke.service.LangPropsService;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Asynchronous image management tasks such as switching all article-associated images to another
 * image bed.
 *
 * @author maxf
 */
@Singleton
public class ImageTaskService {

    /**
     * Logger.
     */
    private static final Logger LOGGER = LogManager.getLogger(ImageTaskService.class);

    /**
     * Maximum number of retained tasks.
     */
    private static final int MAX_TASKS = 30;

    /**
     * Image info management service.
     */
    @Inject
    private ImageInfoMgmtService imageInfoMgmtService;

    /**
     * Language service.
     */
    @Inject
    private LangPropsService langPropsService;

    /**
     * Tasks keyed by task id, guarded by {@link #lock}.
     */
    private final Map<String, Task> tasks = new LinkedHashMap<>();

    /**
     * Tasks lock.
     */
    private final Object lock = new Object();

    /**
     * Single worker executing switch tasks sequentially.
     */
    private final ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
        final Thread thread = new Thread(runnable, "solo-image-task");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * Starts an asynchronous switch-all task.
     *
     * @param target      "local", "ld246" or "other"
     * @param currentUser the specified current user
     * @param scheme      the request scheme captured from the request thread
     * @param host        the request host captured from the request thread
     * @param port        the request port captured from the request thread
     * @return result JSON with task snapshot on success
     */
    public JSONObject startSwitchAll(final String target, final JSONObject currentUser,
                                     final String scheme, final String host, final String port) {
        if (!"local".equals(target) && !"ld246".equals(target) && !"other".equals(target)) {
            return new JSONObject().put("succ", false).put("msg", "未知的目标图床");
        }
        final Task task;
        synchronized (lock) {
            for (final Task existing : tasks.values()) {
                if (existing.isRunning()) {
                    return new JSONObject().put("succ", false)
                            .put("msg", langPropsService.get("imageListTaskInProgressLabel"));
                }
            }
            task = new Task("switchAll", target);
            tasks.put(task.id, task);
            trimTasks();
        }

        executor.submit(() -> {
            if (StringUtils.isNotBlank(scheme)) {
                Latkes.setScheme(scheme);
            }
            if (StringUtils.isNotBlank(host)) {
                Latkes.setHost(host);
            }
            if (StringUtils.isNotBlank(port)) {
                Latkes.setPort(port);
            }
            try {
                final JSONObject result = imageInfoMgmtService.switchAll(target, currentUser,
                        progress -> task.updateProgress(progress));
                final String targetName;
                if ("local".equals(target)) {
                    targetName = langPropsService.get("imageListSwitchLocalLabel");
                } else if ("ld246".equals(target)) {
                    targetName = langPropsService.get("imageListSwitchCloudLabel");
                } else {
                    targetName = langPropsService.get("imageListSwitchOtherLabel");
                }
                task.finish(result, targetName);
            } catch (final Throwable e) {
                LOGGER.log(Level.ERROR, "Runs image task failed [target=" + target + "]", e);
                task.fail(StringUtils.defaultIfBlank(e.getMessage(), "切换失败"));
            } finally {
                Latkes.clearSchemeHostPort();
            }
        });

        return new JSONObject().put("succ", true)
                .put("msg", langPropsService.get("imageListTaskStartedLabel"))
                .put("taskId", task.id)
                .put("task", task.snapshot());
    }

    /**
     * Gets recent image tasks ordered by start time descending.
     *
     * @return tasks result JSON
     */
    public JSONObject getTasks() {
        final List<Task> snapshot = new ArrayList<>();
        synchronized (lock) {
            snapshot.addAll(tasks.values());
        }
        Collections.sort(snapshot, new Comparator<Task>() {
            @Override
            public int compare(final Task a, final Task b) {
                return Long.compare(b.startTime, a.startTime);
            }
        });
        final JSONArray list = new JSONArray();
        boolean running = false;
        for (final Task task : snapshot) {
            if (task.isRunning()) {
                running = true;
            }
            list.put(task.snapshot());
        }
        return new JSONObject().put("tasks", list).put("running", running);
    }

    /**
     * Gets a task snapshot by id.
     *
     * @param taskId the specified task id
     * @return task snapshot, or {@code null}
     */
    public JSONObject getTask(final String taskId) {
        if (StringUtils.isBlank(taskId)) {
            return null;
        }
        synchronized (lock) {
            final Task task = tasks.get(taskId);
            return null == task ? null : task.snapshot();
        }
    }

    private void trimTasks() {
        if (tasks.size() <= MAX_TASKS) {
            return;
        }
        final List<Task> ordered = new ArrayList<>(tasks.values());
        Collections.sort(ordered, new Comparator<Task>() {
            @Override
            public int compare(final Task a, final Task b) {
                return Long.compare(a.startTime, b.startTime);
            }
        });
        final int removeCount = ordered.size() - MAX_TASKS;
        for (int i = 0; i < removeCount; i++) {
            final Task task = ordered.get(i);
            if (!task.isRunning()) {
                tasks.remove(task.id);
            }
        }
    }

    /**
     * Asynchronous image task.
     */
    private static final class Task {

        private final String id;
        private final String action;
        private final String target;
        private final long startTime;
        private long endTime;
        private String status = "running";
        private String message = "";
        private int total;
        private int processed;
        private int skipped;
        private int failed;
        private JSONArray errors = new JSONArray();

        private Task(final String action, final String target) {
            this.id = UUID.randomUUID().toString().replace("-", "");
            this.action = action;
            this.target = target;
            this.startTime = System.currentTimeMillis();
        }

        private synchronized boolean isRunning() {
            return "running".equals(status);
        }

        private synchronized void updateProgress(final JSONObject progress) {
            if (null == progress) {
                return;
            }
            total = progress.optInt("total", total);
            processed = progress.optInt("processed", processed);
            skipped = progress.optInt("skipped", skipped);
            failed = progress.optInt("failed", failed);
        }

        private synchronized void finish(final JSONObject result, final String targetName) {
            final boolean succ = null != result && result.optBoolean("succ", false);
            total = null == result ? total : result.optInt("total", total);
            processed = null == result ? processed : result.optInt("processed", processed);
            skipped = null == result ? skipped : result.optInt("skipped", skipped);
            failed = null == result ? failed : result.optInt("failed", failed);
            if (null != result && result.has("errors")) {
                errors = result.optJSONArray("errors");
                if (null == errors) {
                    errors = new JSONArray();
                }
            }
            status = succ ? "success" : "failed";
            if (succ) {
                message = "已切换到" + targetName + "：处理 " + processed + " 张，跳过 " + skipped +
                        " 张，失败 " + failed + " 张";
            } else {
                message = null == result ? "切换失败" : StringUtils.defaultIfBlank(result.optString("msg"), "切换失败");
            }
            endTime = System.currentTimeMillis();
        }

        private synchronized void fail(final String failMessage) {
            status = "failed";
            message = failMessage;
            endTime = System.currentTimeMillis();
        }

        private synchronized JSONObject snapshot() {
            return new JSONObject()
                    .put("id", id)
                    .put("action", action)
                    .put("target", target)
                    .put("status", status)
                    .put("running", "running".equals(status))
                    .put("message", message)
                    .put("total", total)
                    .put("processed", processed)
                    .put("skipped", skipped)
                    .put("failed", failed)
                    .put("errors", new JSONArray(errors.toString()))
                    .put("startTime", startTime)
                    .put("endTime", endTime);
        }
    }
}
