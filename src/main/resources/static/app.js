(function () {
    'use strict';

    var $ = function (selector, root) {
        return (root || document).querySelector(selector);
    };

    var toastTimer = null;
    var terminalStatuses = ['SUCCEEDED', 'FAILED', 'CANCELLED'];

    function toast(message, kind) {
        var el = document.getElementById('toast');
        if (!el) {
            return;
        }
        el.textContent = message;
        el.classList.toggle('error', kind === 'error');
        el.hidden = false;
        if (toastTimer) {
            clearTimeout(toastTimer);
        }
        toastTimer = setTimeout(function () {
            el.hidden = true;
        }, 4200);
    }

    async function api(path, options) {
        var config = Object.assign({ headers: {} }, options || {});
        if (config.body && typeof config.body !== 'string') {
            config.body = JSON.stringify(config.body);
        }
        if (config.body) {
            config.headers['Content-Type'] = 'application/json';
        }
        var response = await fetch(path, config);
        var text = await response.text();
        var body = null;
        if (text) {
            try {
                body = JSON.parse(text);
            } catch (ignore) {
                body = text;
            }
        }
        if (!response.ok) {
            var message = body && (body.detail || body.title || body.message);
            if (!message) {
                message = 'Request failed (' + response.status + ')';
            }
            var error = new Error(message);
            error.status = response.status;
            error.body = body;
            throw error;
        }
        return body;
    }

    function setBadge(el, value, prefix) {
        if (!el || !value) {
            return;
        }
        el.textContent = value;
        el.className = 'badge ' + prefix + '-' + value.toLowerCase();
    }

    function setText(id, value) {
        var el = document.getElementById(id);
        if (el) {
            el.textContent = value;
        }
    }

    function showError(id, message) {
        var el = document.getElementById(id);
        if (!el) {
            return;
        }
        if (message) {
            el.textContent = message;
            el.hidden = false;
        } else {
            el.textContent = '';
            el.hidden = true;
        }
    }

    function hide(id) {
        var el = document.getElementById(id);
        if (el) {
            el.hidden = true;
        }
    }

    function pretty(value) {
        if (value === null || value === undefined) {
            return '';
        }
        if (typeof value === 'string') {
            try {
                return JSON.stringify(JSON.parse(value), null, 2);
            } catch (ignore) {
                return value;
            }
        }
        try {
            return JSON.stringify(value, null, 2);
        } catch (ignore) {
            return String(value);
        }
    }

    function formatCost(value) {
        var number = Number(value);
        if (!Number.isFinite(number)) {
            return value === null || value === undefined ? '—' : String(value);
        }
        return number.toFixed(6).replace(/0+$/, '').replace(/\.$/, '') || '0';
    }

    function formatPercent(value) {
        var number = Number(value);
        return (Number.isFinite(number) ? number * 100 : 0).toFixed(1) + '%';
    }

    function meta(text, mono) {
        var span = document.createElement('span');
        span.className = mono ? 'muted mono small' : 'muted small';
        span.textContent = text;
        return span;
    }

    function detailsBlock(label, text, className) {
        var details = document.createElement('details');
        details.className = className || 'tool-block';
        var summary = document.createElement('summary');
        summary.textContent = label;
        var pre = document.createElement('pre');
        pre.textContent = text;
        details.appendChild(summary);
        details.appendChild(pre);
        return details;
    }

    /* ---------------------------------------------------------------- dashboard */

    var SAMPLES = {
        'orders-user': {
            sql: 'SELECT * FROM orders WHERE user_id = 12345',
            latency: 123
        },
        'orders-date': {
            sql: "SELECT * FROM orders WHERE DATE(created_at) = '2025-06-15'",
            latency: 180
        },
        'orders-deep': {
            sql: 'SELECT * FROM orders ORDER BY created_at DESC LIMIT 20 OFFSET 200000',
            latency: 260
        },
        'orders-or': {
            sql: "SELECT * FROM orders WHERE status = 'PENDING' OR amount > 500",
            latency: 150
        }
    };

    function initDashboard() {
        var form = document.getElementById('new-run-form');
        var sample = document.getElementById('sample-query');
        var sql = document.getElementById('sql-input');
        var latency = document.getElementById('latency-input');

        if (sample && sql && latency) {
            sample.addEventListener('change', function () {
                var preset = SAMPLES[sample.value];
                if (preset) {
                    sql.value = preset.sql;
                    latency.value = String(preset.latency);
                }
            });
        }

        if (!form) {
            return;
        }

        form.addEventListener('submit', async function (event) {
            event.preventDefault();
            var button = $('button[type="submit"]', form);
            showError('run-form-error', '');
            var statement = sql.value.trim();
            if (!statement) {
                showError('run-form-error', 'Enter a SQL statement to diagnose.');
                return;
            }
            button.disabled = true;
            var original = button.textContent;
            button.textContent = 'Starting…';
            try {
                var run = await api('/api/runs', {
                    method: 'POST',
                    body: {
                        agent: 'mysql-diagnosis',
                        input: {
                            sql: statement,
                            observedLatencyMs: Number(latency.value) || 0
                        },
                        promptVersion: document.getElementById('prompt-version').value,
                        model: document.getElementById('model-input').value.trim()
                    }
                });
                window.location.href = '/runs/' + encodeURIComponent(run.id);
            } catch (error) {
                showError('run-form-error', error.message);
                button.disabled = false;
                button.textContent = original;
            }
        });
    }

    /* ---------------------------------------------------------------- run page */

    function initRunPage() {
        var runId = window.__RUN_ID__;
        if (!runId) {
            return;
        }

        var timeline = document.getElementById('timeline');
        var stepCards = new Map();
        if (timeline) {
            Array.prototype.forEach.call(timeline.querySelectorAll('.step-card[data-step-no]'), function (card) {
                stepCards.set(card.dataset.stepNo, card);
            });
        }

        var runStatus = window.__RUN_STATUS__ || 'RUNNING';
        var initialStatus = runStatus;

        function buildStepCard(step) {
            var card = document.createElement('article');
            card.className = 'step-card';
            card.dataset.stepNo = String(step.stepNo);

            var rail = document.createElement('div');
            rail.className = 'step-rail';
            var number = document.createElement('span');
            number.className = 'step-no';
            number.textContent = String(step.stepNo);
            var line = document.createElement('span');
            line.className = 'step-line';
            rail.appendChild(number);
            rail.appendChild(line);

            var body = document.createElement('div');
            body.className = 'step-body';

            var head = document.createElement('div');
            head.className = 'step-head';
            var badge = document.createElement('span');
            badge.className = 'badge state-' + String(step.state).toLowerCase();
            badge.textContent = step.state;
            head.appendChild(badge);
            if (step.model) {
                head.appendChild(meta(step.model, true));
            }
            head.appendChild(meta((step.promptTokens || 0) + ' / ' + (step.completionTokens || 0) + ' tokens'));
            head.appendChild(meta((step.latencyMs || 0) + ' ms'));
            body.appendChild(head);

            if (step.reasoning) {
                var reasoning = document.createElement('div');
                reasoning.className = 'reasoning';
                reasoning.appendChild(detailsBlock('Reasoning', step.reasoning));
                body.appendChild(reasoning);
            }

            if (step.content) {
                var content = document.createElement('pre');
                content.className = 'content';
                content.textContent = step.content;
                body.appendChild(content);
            }

            if (step.toolCalls) {
                body.appendChild(detailsBlock('Tool calls', pretty(step.toolCalls)));
            }

            if (step.observation) {
                body.appendChild(detailsBlock('Observation', pretty(step.observation)));
            }

            card.appendChild(rail);
            card.appendChild(body);
            return card;
        }

        function upsertStep(step) {
            if (!timeline || !step) {
                return;
            }
            var key = String(step.stepNo);
            var card = buildStepCard(step);
            var existing = stepCards.get(key);
            if (existing) {
                existing.replaceWith(card);
            } else {
                timeline.appendChild(card);
            }
            stepCards.set(key, card);
            var empty = document.getElementById('empty-trace');
            if (empty) {
                empty.remove();
            }
        }

        function renderFinal(result) {
            var slot = document.getElementById('final-answer-slot');
            if (!slot || result === null || result === undefined) {
                return;
            }
            slot.textContent = '';
            var box = document.createElement('div');
            box.className = 'final-answer';
            var pre = document.createElement('pre');
            pre.textContent = pretty(result);
            box.appendChild(pre);
            slot.appendChild(box);
        }

        function renderToolCalls(calls) {
            var body = document.getElementById('tool-calls-body');
            if (!body) {
                return;
            }
            body.textContent = '';
            if (!calls || calls.length === 0) {
                var emptyRow = document.createElement('tr');
                var emptyCell = document.createElement('td');
                emptyCell.colSpan = 5;
                emptyCell.className = 'empty';
                emptyCell.textContent = 'No tool calls yet.';
                emptyRow.appendChild(emptyCell);
                body.appendChild(emptyRow);
                return;
            }
            calls.forEach(function (call) {
                var row = document.createElement('tr');
                var step = document.createElement('td');
                step.textContent = call.stepNo;
                var tool = document.createElement('td');
                tool.className = 'mono small';
                tool.textContent = call.toolName;
                var status = document.createElement('td');
                var badge = document.createElement('span');
                badge.className = 'badge status-' + String(call.status).toLowerCase();
                badge.textContent = call.status;
                status.appendChild(badge);
                var duration = document.createElement('td');
                duration.className = 'muted';
                duration.textContent = (call.durationMs || 0) + ' ms';
                var result = document.createElement('td');
                result.className = 'mono small';
                var speedup = call.result && call.result.data ? call.result.data.speedup : null;
                result.textContent = speedup === null || speedup === undefined ? '—' : speedup + 'x';
                row.appendChild(step);
                row.appendChild(tool);
                row.appendChild(status);
                row.appendChild(duration);
                row.appendChild(result);
                body.appendChild(row);
            });
        }

        function applyRun(view) {
            runStatus = view.status;
            setBadge(document.getElementById('run-status'), view.status, 'status');
            setBadge(document.getElementById('run-state'), view.state, 'state');
            setText('stat-steps', String(view.stepNo || 0));
            var promptTokens = view.totalPromptTokens || 0;
            var completionTokens = view.totalCompletionTokens || 0;
            setText('stat-tokens', String(promptTokens + completionTokens));
            setText('stat-tokens-foot', promptTokens + ' in / ' + completionTokens + ' out');
            setText('stat-cost', formatCost(view.estimatedCost));
            setText('stat-duration', ((view.durationMs || 0) / 1000).toFixed(1) + 's');
            showError('run-error', view.error);

            (view.steps || []).forEach(upsertStep);
            renderToolCalls(view.toolCalls || []);

            if (view.result !== null && view.result !== undefined) {
                renderFinal(view.result);
            }
            if (terminalStatuses.indexOf(view.status) >= 0) {
                finishActions();
            }
        }

        function finishActions() {
            ['resume-btn', 'cancel-btn', 'crash-btn'].forEach(function (id) {
                var button = document.getElementById(id);
                if (button) {
                    button.hidden = true;
                }
            });
        }

        function updateStatus(event) {
            runStatus = event.status;
            setBadge(document.getElementById('run-status'), event.status, 'status');
            setBadge(document.getElementById('run-state'), event.state, 'state');
            if (typeof event.stepNo === 'number') {
                setText('stat-steps', String(event.stepNo));
            }
            if (event.status === 'RUNNING') {
                var crash = document.getElementById('crash-btn');
                if (crash) {
                    crash.disabled = false;
                }
            }
        }

        function connect() {
            var source = new EventSource('/api/runs/' + encodeURIComponent(runId) + '/events');
            var reported = false;

            source.addEventListener('snapshot', function (event) {
                try {
                    applyRun(JSON.parse(event.data));
                } catch (ignore) {
                    /* keep the server-rendered view */
                }
            });

            source.addEventListener('status', function (event) {
                try {
                    updateStatus(JSON.parse(event.data));
                } catch (ignore) {
                    /* ignore malformed event */
                }
            });

            source.addEventListener('step', function (event) {
                try {
                    upsertStep(JSON.parse(event.data));
                } catch (ignore) {
                    /* ignore malformed event */
                }
            });

            source.addEventListener('notice', function (event) {
                try {
                    var notice = JSON.parse(event.data);
                    var banner = document.getElementById('notice');
                    if (banner && notice.message) {
                        banner.textContent = notice.message;
                        banner.hidden = false;
                    }
                    toast(notice.message || 'Runtime notice');
                } catch (ignore) {
                    /* ignore malformed event */
                }
            });

            source.addEventListener('done', function (event) {
                var done = null;
                try {
                    done = JSON.parse(event.data);
                } catch (ignore) {
                    /* fall through to a refresh */
                }
                source.close();
                refresh();
                if (done) {
                    updateStatus({
                        status: done.status,
                        state: done.status === 'SUCCEEDED' ? 'DONE' : done.status,
                        stepNo: undefined
                    });
                    if (done.result) {
                        renderFinal(done.result);
                    }
                    if (done.error) {
                        showError('run-error', done.error);
                    }
                    toast('Run ' + String(done.status).toLowerCase() + '.');
                }
            });

            source.onerror = function () {
                if (terminalStatuses.indexOf(runStatus) < 0 && !reported) {
                    reported = true;
                    toast('Stream disconnected. Reconnecting…', 'error');
                    setTimeout(function () {
                        reported = false;
                    }, 8000);
                }
            };
        }

        async function refresh() {
            try {
                applyRun(await api('/api/runs/' + encodeURIComponent(runId)));
            } catch (ignore) {
                /* the stream already carries the terminal state */
            }
        }

        function actionButton(id, path, options) {
            var button = document.getElementById(id);
            if (!button) {
                return;
            }
            button.addEventListener('click', async function () {
                if (options.confirm && !window.confirm(options.confirm)) {
                    return;
                }
                button.disabled = true;
                try {
                    await api(path, { method: 'POST' });
                    toast(options.message);
                    if (options.reload) {
                        window.setTimeout(function () {
                            window.location.reload();
                        }, 600);
                    }
                    if (options.hide) {
                        button.hidden = true;
                    }
                } catch (error) {
                    toast(error.message, 'error');
                } finally {
                    button.disabled = false;
                }
            });
        }

        var base = '/api/runs/' + encodeURIComponent(runId);
        actionButton('resume-btn', base + '/resume', {
            message: 'Resume requested.',
            reload: true
        });
        actionButton('cancel-btn', base + '/cancel', {
            message: 'Cancel requested at the next step boundary.',
            confirm: 'Cancel this run at the next step boundary?',
            reload: true
        });
        actionButton('crash-btn', base + '/crash', {
            message: 'Crash scheduled. Recovery will resume from the last checkpoint.'
        });

        if (terminalStatuses.indexOf(initialStatus) < 0) {
            connect();
        }
    }

    /* ---------------------------------------------------------------- evals list */

    function initEvalsPage() {
        var form = document.getElementById('new-eval-form');
        if (!form) {
            return;
        }
        form.addEventListener('submit', async function (event) {
            event.preventDefault();
            var button = $('button[type="submit"]', form);
            showError('eval-form-error', '');
            var limitValue = document.getElementById('eval-limit').value.trim();
            var baselineValue = document.getElementById('eval-baseline').value;
            var payload = {
                datasetVersion: document.getElementById('eval-dataset').value,
                promptVersion: document.getElementById('eval-prompt').value,
                model: document.getElementById('eval-model').value.trim(),
                limit: limitValue ? Number(limitValue) : null,
                baselineId: baselineValue || null
            };
            button.disabled = true;
            var original = button.textContent;
            button.textContent = 'Starting…';
            try {
                var evalRun = await api('/api/evals', { method: 'POST', body: payload });
                window.location.href = '/evals/' + encodeURIComponent(evalRun.id);
            } catch (error) {
                showError('eval-form-error', error.message);
                button.disabled = false;
                button.textContent = original;
            }
        });
    }

    /* ---------------------------------------------------------------- eval page */

    function initEvalPage() {
        var evalId = window.__EVAL_ID__;
        if (!evalId) {
            return;
        }
        var status = window.__EVAL_STATUS__;
        var timer = null;
        var table = document.querySelector('.data-table tbody');

        function updateSummary(view) {
            setBadge(document.getElementById('eval-status'), view.status, 'status');
            var badge = document.querySelector('.run-actions .badge:not(#eval-status)');
            if (badge) {
                badge.textContent = view.casesPassed + '/' + view.casesTotal + ' cases';
            }
            var progress = document.querySelector('#running-notice .progress span');
            if (progress) {
                var total = view.casesTotal || 0;
                progress.style.width = (total === 0 ? 0 : view.casesPassed * 100 / total) + '%';
            }
            var rate = document.getElementById('pass-rate-value');
            if (rate) {
                rate.textContent = ((view.casesTotal || 0) === 0
                    ? 0
                    : view.casesPassed * 100 / view.casesTotal).toFixed(1) + '%';
            }
            var foot = document.getElementById('pass-rate-foot');
            if (foot) {
                foot.textContent = view.casesPassed + ' of ' + view.casesTotal + ' cases';
            }
        }

        function resultRow(result) {
            var row = document.createElement('tr');
            row.className = result.passed ? 'row-pass' : 'row-fail';

            var caseCell = document.createElement('td');
            if (result.runId) {
                var link = document.createElement('a');
                link.className = 'mono';
                link.href = '/runs/' + encodeURIComponent(result.runId);
                link.textContent = result.caseId;
                caseCell.appendChild(link);
            } else {
                caseCell.className = 'mono';
                caseCell.textContent = result.caseId;
            }

            var resultCell = document.createElement('td');
            var badge = document.createElement('span');
            badge.className = 'badge ' + (result.passed ? 'status-succeeded' : 'status-failed');
            badge.textContent = result.passed ? 'PASS' : 'FAIL';
            resultCell.appendChild(badge);

            var score = document.createElement('td');
            score.className = 'mono';
            score.textContent = Number(result.score || 0).toFixed(2);

            var speedup = document.createElement('td');
            speedup.className = 'mono';
            speedup.textContent = result.speedup === null || result.speedup === undefined
                ? '—'
                : Number(result.speedup).toFixed(1) + 'x';

            var judge = document.createElement('td');
            judge.className = 'mono';
            judge.textContent = result.judgeScore === null || result.judgeScore === undefined
                ? '—'
                : Number(result.judgeScore).toFixed(1);

            var steps = document.createElement('td');
            steps.className = 'mono';
            steps.textContent = result.checks && result.checks.steps !== undefined
                ? result.checks.steps
                : '—';

            var latency = document.createElement('td');
            latency.className = 'muted';
            latency.textContent = result.latencyMs === null || result.latencyMs === undefined
                ? '—'
                : (result.latencyMs / 1000).toFixed(1) + 's';

            var cost = document.createElement('td');
            cost.className = 'mono small';
            cost.textContent = formatCost(result.estimatedCost);

            var why = document.createElement('td');
            why.className = 'muted small';
            why.textContent = result.failureReason || '—';

            [caseCell, resultCell, score, speedup, judge, steps, latency, cost, why]
                .forEach(function (cell) {
                    row.appendChild(cell);
                });
            return row;
        }

        function renderResults(results) {
            if (!table) {
                return;
            }
            table.textContent = '';
            if (!results || results.length === 0) {
                var emptyRow = document.createElement('tr');
                var emptyCell = document.createElement('td');
                emptyCell.colSpan = 9;
                emptyCell.className = 'empty';
                emptyCell.textContent = 'Cases will appear here as they complete.';
                emptyRow.appendChild(emptyCell);
                table.appendChild(emptyRow);
                return;
            }
            results.forEach(function (result) {
                table.appendChild(resultRow(result));
            });
        }

        async function refresh() {
            try {
                var view = await api('/api/evals/' + encodeURIComponent(evalId));
                updateSummary(view);
                renderResults(view.results);
                if (view.status !== 'RUNNING' && view.status !== 'PENDING') {
                    window.clearInterval(timer);
                    window.location.reload();
                }
            } catch (ignore) {
                /* transient error; the next tick retries */
            }
        }

        if (status === 'RUNNING' || status === 'PENDING') {
            timer = window.setInterval(refresh, 3000);
        }

        var compareButton = document.getElementById('compare-btn');
        if (compareButton) {
            compareButton.addEventListener('click', async function () {
                var baseline = document.getElementById('baseline-select').value;
                var box = document.getElementById('compare-result');
                compareButton.disabled = true;
                try {
                    var query = baseline ? '?baseline=' + encodeURIComponent(baseline) : '';
                    var data = await api('/api/evals/' + encodeURIComponent(evalId) + '/compare' + query);
                    box.hidden = false;
                    box.textContent = '';
                    var grid = document.createElement('div');
                    grid.className = 'compare-grid';
                    [
                        ['Pass rate', formatPercent(data.currentPassRate),
                            'baseline ' + formatPercent(data.baselinePassRate),
                            data.passRateDelta < 0 ? 'gate-fail' : 'gate-pass'],
                        ['Δ pass rate', (data.passRateDelta >= 0 ? '+' : '') + (data.passRateDelta * 100).toFixed(1) + ' pts',
                            'threshold ' + formatPercent(data.threshold), data.regression ? 'gate-fail' : 'gate-pass'],
                        ['Avg latency', (data.currentLatencyMs / 1000).toFixed(1) + 's',
                            'baseline ' + (data.baselineLatencyMs / 1000).toFixed(1) + 's', ''],
                        ['Cost', Number(data.currentCost).toFixed(4),
                            'baseline ' + Number(data.baselineCost).toFixed(4), '']
                    ].forEach(function (item) {
                        var cell = document.createElement('div');
                        var label = document.createElement('span');
                        label.textContent = item[0];
                        var value = document.createElement('strong');
                        value.textContent = item[1];
                        if (item[3]) {
                            value.className = item[3];
                        }
                        var foot = document.createElement('span');
                        foot.textContent = item[2];
                        cell.appendChild(label);
                        cell.appendChild(value);
                        cell.appendChild(foot);
                        grid.appendChild(cell);
                    });
                    box.appendChild(grid);
                    var verdict = document.createElement('p');
                    verdict.style.marginTop = '10px';
                    verdict.className = data.regression ? 'gate-fail' : 'gate-pass';
                    verdict.textContent = data.baselineId === null
                        ? 'No baseline selected, so the comparison has no reference point.'
                        : (data.regression ? 'Regression detected.' : 'No regression.');
                    box.appendChild(verdict);
                } catch (error) {
                    box.hidden = false;
                    box.textContent = error.message;
                } finally {
                    compareButton.disabled = false;
                }
            });
        }

        var gateButton = document.getElementById('gate-btn');
        if (gateButton) {
            gateButton.addEventListener('click', async function () {
                var baseline = document.getElementById('baseline-select').value;
                var query = baseline ? '?baseline=' + encodeURIComponent(baseline) : '';
                var box = document.getElementById('gate-result');
                gateButton.disabled = true;
                try {
                    var response = await fetch('/api/evals/' + encodeURIComponent(evalId) + '/gate' + query, {
                        method: 'POST'
                    });
                    var data = await response.json().catch(function () {
                        return null;
                    });
                    if (!data) {
                        throw new Error('Gate returned an unreadable response (' + response.status + ')');
                    }
                    box.hidden = false;
                    box.textContent = '';
                    var title = document.createElement('p');
                    title.className = data.passed ? 'gate-pass' : 'gate-fail';
                    title.textContent = data.passed ? 'GATE PASSED' : 'GATE FAILED';
                    var reason = document.createElement('p');
                    reason.className = 'muted small';
                    reason.style.marginTop = '6px';
                    reason.textContent = data.reason + ' · current ' + formatPercent(data.currentPassRate)
                        + ' · baseline ' + formatPercent(data.baselinePassRate)
                        + ' · threshold ' + formatPercent(data.threshold);
                    box.appendChild(title);
                    box.appendChild(reason);
                } catch (error) {
                    box.hidden = false;
                    box.textContent = error.message;
                } finally {
                    gateButton.disabled = false;
                }
            });
        }
    }

    window.AgentProbe = {
        initDashboard: initDashboard,
        initRunPage: initRunPage,
        initEvalsPage: initEvalsPage,
        initEvalPage: initEvalPage
    };
})();
