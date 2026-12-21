/*
 * Adapted from ShiGuangSchedule/shiguang_warehouse, resources/zhengfang_jiaowu/zhengfang_01.js.
 * Upstream blob: 6823092665316aa68e980fe36eef68e504a9f2bf
 *
 * MIT License
 *
 * Copyright (c) 2025 星河欲转
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

(async () => {
    const bridge = window.shiguangBridgePromise;
    const help = "请先登录教务系统，打开个人课表查询，选择学年学期并点击查询。";
    const text = (element) => element?.textContent.trim() || "";
    const courseName = (element) => text(element).replace(/[●★○]/g, "").trim();
    const clean = (value) => value.replace(/[（]/g, "(").replace(/[）]/g, ")").replace(/[－–—~～至]/g, "-");

    function sections(value) {
        const match = clean(value).match(/(\d+)(?:\s*-\s*(\d+))?\s*节?/);
        if (!match) return null;
        const startSection = Number(match[1]);
        const endSection = Number(match[2] || match[1]);
        if (!Number.isSafeInteger(startSection) || !Number.isSafeInteger(endSection) ||
            startSection < 1 || endSection < startSection || endSection > 2147483647) {
            return null;
        }
        return { startSection, endSection };
    }

    function weeks(value) {
        const ranges = clean(value).replace(/周/g, "").matchAll(/(\d+)(?:\s*-\s*(\d+))?\s*(?:\(\s*([单双])\s*\))?/g);
        const result = new Set();
        for (const [, first, last, parity] of ranges) {
            const start = Number(first);
            const end = Number(last || first);
            for (let week = Math.max(start, 1); week <= Math.min(end, 53); week++) {
                if (parity === "单" && week % 2 === 0) continue;
                if (parity === "双" && week % 2 !== 0) continue;
                result.add(week);
            }
        }
        return Array.from(result).sort((left, right) => left - right);
    }

    function field(element, label) {
        return text(element).replace(label, "").trim();
    }

    function parseGrid(table) {
        const rows = [];
        for (const cell of table.querySelectorAll("td.td_wrap[id]")) {
            const day = Number(cell.id.split("-")[0]);
            if (!Number.isInteger(day) || day < 1 || day > 7) continue;
            for (const entry of cell.querySelectorAll(".timetable_con")) {
                const paragraphs = entry.querySelectorAll("p");
                const session = clean(text(paragraphs[0]));
                const match = session.match(/\(\s*(\d+(?:\s*-\s*\d+)?)\s*节\s*\)\s*(.+)/);
                if (!match) continue;
                const periods = sections(match[1]);
                const courseWeeks = weeks(match[2]);
                const name = courseName(entry.querySelector(".title"));
                if (!name || !periods || !courseWeeks.length) continue;
                rows.push({
                    name, day, weeks: courseWeeks,
                    position: field(paragraphs[1], /^(上课地点|地点|教室)\s*[:：]\s*/),
                    teacher: field(paragraphs[2], /^(教师|任课教师)\s*[:：]\s*/),
                    ...periods,
                });
            }
        }
        return rows;
    }

    function parseList(table) {
        const rows = [];
        const bodies = table.querySelectorAll("tbody");
        const weekdays = "一二三四五六日";
        bodies.forEach((body, index) => {
            const title = text(body.querySelector("tr"));
            const weekday = title.match(/(?:周|星期)([一二三四五六日天])/);
            const day = weekday
                ? weekdays.indexOf(weekday[1] === "天" ? "日" : weekday[1]) + 1
                : index + (bodies.length === 8 ? 0 : 1);
            if (day < 1 || day > 7) return;

            let periods = null;
            for (const row of body.querySelectorAll("tr:not(:first-child)")) {
                const cells = row.querySelectorAll("td");
                if (cells.length > 1) periods = sections(text(cells[0]));
                const entry = cells.length > 1 ? cells[1] : cells[0];
                if (!periods || !entry) continue;

                const name = courseName(entry.querySelector(".title"));
                const values = entry.querySelectorAll("p font");
                const courseWeeks = weeks(text(values[0]));
                if (!name || !courseWeeks.length) continue;
                rows.push({
                    name, day, weeks: courseWeeks,
                    position: field(values[1], /^(上课地点|地点|教室)\s*[:：]\s*/),
                    teacher: field(values[2], /^(教师|任课教师)\s*[:：]\s*/),
                    ...periods,
                });
            }
        });
        return rows;
    }

    function readCourses(doc) {
        const list = doc.querySelector("#kblist_table");
        const grid = doc.querySelector("#kbgrid_table_0");
        const preferList = doc.querySelector("#shcPDF")?.dataset.type === "list";
        const preferred = preferList ? list && parseList(list) : grid && parseGrid(grid);
        if (preferred?.length) return preferred;
        const other = preferList ? grid && parseGrid(grid) : list && parseList(list);
        if (other?.length) return other;

        for (const frame of doc.querySelectorAll("iframe, frame")) {
            const child = frame.contentDocument;
            if (!child || child.location?.origin !== window.location.origin) continue;
            const courses = readCourses(child);
            if (courses.length) return courses;
        }
        return [];
    }

    try {
        if (window.location.origin !== "https://jwgl.cdysxy.com") {
            await bridge.showAlert("教务系统导入", help, "确定");
            return;
        }
        const courses = readCourses(document);
        if (!courses.length) {
            await bridge.showAlert("未找到可导入的课程", help, "确定");
            return;
        }
        const confirmed = await bridge.showAlert(
            "教务系统导入",
            "将用教务系统当前查询结果覆盖刚刚选中的课表。请确认学年和学期。",
            "确认导入",
        );
        if (!confirmed) return;
        await bridge.saveImportedCourses(JSON.stringify(courses));
        window.shiguangBridge.notifyTaskCompletion();
    } catch (_) {
        await bridge.showAlert("导入失败", "请重新打开个人课表查询，确认课表已加载后再试。", "确定");
    }
})();
