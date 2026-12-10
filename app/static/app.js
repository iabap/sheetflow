const $ = (s) => document.querySelector(s);
const state = { ar: null, ledger: null, taskId: null, timer: null };

/* ---------- 文件选择 ---------- */
function bindDrop(dropEl, inputEl, nameEl, key) {
  inputEl.addEventListener("change", () => {
    const f = inputEl.files[0];
    if (f) setFile(f, dropEl, nameEl, key);
  });
  ["dragenter", "dragover"].forEach((ev) =>
    dropEl.addEventListener(ev, (e) => { e.preventDefault(); dropEl.classList.add("on"); })
  );
  ["dragleave", "drop"].forEach((ev) =>
    dropEl.addEventListener(ev, (e) => { e.preventDefault(); dropEl.classList.remove("on"); })
  );
  dropEl.addEventListener("drop", (e) => {
    const f = e.dataTransfer.files[0];
    if (f) {
      inputEl.files = e.dataTransfer.files;
      setFile(f, dropEl, nameEl, key);
    }
  });
}

function setFile(file, dropEl, nameEl, key) {
  if (!/\.(xlsx|xls)$/i.test(file.name)) {
    nameEl.textContent = "请选择 .xlsx 文件";
    nameEl.classList.remove("ok");
    return;
  }
  state[key] = file;
  dropEl.classList.add("on");
  nameEl.textContent = file.name + "  ·  " + (file.size / 1024).toFixed(0) + " KB";
  nameEl.classList.add("ok");
  refreshBtn();
}

function refreshBtn() {
  const ready = state.ar && state.ledger;
  $("#btnRun").disabled = !ready;
  $("#tip").textContent = ready ? "" : "请先选择两个数据文件";
}

function toB64(file) {
  return new Promise((res, rej) => {
    const r = new FileReader();
    r.onload = () => res(String(r.result).split(",")[1] || "");
    r.onerror = rej;
    r.readAsDataURL(file);
  });
}

/* ---------- 生成 ---------- */
async function run() {
  const btn = $("#btnRun");
  btn.disabled = true;
  btn.textContent = "生成中…";
  $("#tip").textContent = "";
  $("#resultCard").hidden = true;
  $("#progressCard").hidden = false;
  $("#logBox").innerHTML = "";
  setBar(2, "准备上传…");

  try {
    const [arB64, lgB64] = await Promise.all([toB64(state.ar), toB64(state.ledger)]);
    const resp = await fetch("/api/generate", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        ar_b64: arB64,
        ledger_b64: lgB64,
        cutoff: $("#cutoff").value || "2026-10-31",
        do_recalc: $("#doRecalc").checked,
      }),
    });
    const j = await resp.json();
    if (j.error) throw new Error(j.error);
    state.taskId = j.task_id;
    poll();
  } catch (e) {
    fail(e.message || String(e));
  }
}

function poll() {
  clearInterval(state.timer);
  state.timer = setInterval(async () => {
    try {
      const r = await fetch("/api/progress?t=" + state.taskId);
      const p = await r.json();
      setBar(p.pct || 0, p.message || "");
      renderLogs(p.logs || []);
      if (p.error) { fail(p.error); return; }
      if (p.done) {
        clearInterval(state.timer);
        if (p.error) return fail(p.error);
        await showResult();
      }
    } catch (e) {
      fail(e.message || String(e));
    }
  }, 700);
}

function setBar(pct, msg) {
  $("#barIn").style.width = Math.max(0, Math.min(100, pct)) + "%";
  $("#pctText").textContent = (pct || 0) + "%";
  if (msg) $("#pctText").title = msg;
}

function renderLogs(logs) {
  const box = $("#logBox");
  if (logs.length === box.children.length) return;
  box.innerHTML = logs.map((l) => `<div>${escapeHtml(l)}</div>`).join("");
  box.scrollTop = box.scrollHeight;
}

function escapeHtml(s) {
  return String(s).replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
}

function money(v) {
  return (v === null || v === undefined) ? "-" :
    Number(v).toLocaleString("zh-CN", { minimumFractionDigits: 2, maximumFractionDigits: 2 });
}

async function showResult() {
  const r = await fetch("/api/result?t=" + state.taskId);
  const d = await r.json();
  if (d.error) return fail(d.error);

  const s = d.summary || {};
  const diff = (s.amount || 0) - (s.ar_total || 0);
  const okAll = Math.abs(diff) < 0.01;
  $("#stats").innerHTML = [
    ["出函份数", `${s.count} / ${s.total_letters} 封`, ""],
    ["函面合计", money(s.amount), "ok"],
    ["底稿合计", money(s.ar_total), ""],
    ["差额", money(diff), okAll ? "ok" : "bad"],
    ["含未发货", `${s.unshipped_count} 封 / ${money(s.unshipped_amount)}`, ""],
  ].map(([k, v, cls]) => `<div class="stat"><div class="k">${k}</div><div class="v ${cls}">${v}</div></div>`).join("");

  $("#tbl tbody").innerHTML = (d.rows || []).map((x) => `
    <tr>
      <td>${x["编号"]}</td>
      <td>${escapeHtml(x["客户"])}</td>
      <td>${escapeHtml(x["销区"] || "")}</td>
      <td class="n">${x["合同数"]}</td>
      <td class="n">${money(x["已发货"])}</td>
      <td class="n">${money(x["未发货"])}</td>
      <td class="n">${money(x["函面合计"])}</td>
      <td class="n">${x["明细行数"]}</td>
      <td class="n">${money(x["往来明细净额"])}</td>
      <td><span class="pill ${x["状态"] === "OK" ? "ok" : "bad"}">${x["状态"]}</span></td>
    </tr>`).join("");

  $("#resultCard").hidden = false;
  $("#btnDownload").onclick = () => { location.href = "/api/download?t=" + state.taskId; };
  setBar(100, "完成");
  const btn = $("#btnRun");
  btn.disabled = false;
  btn.textContent = "重新生成";
  if (s.recalc) addLog(`提示：${s.recalc}`);
  $("#resultCard").scrollIntoView({ behavior: "smooth", block: "start" });
}

function addLog(msg) {
  const box = $("#logBox");
  const div = document.createElement("div");
  div.textContent = msg;
  box.appendChild(div);
  box.scrollTop = box.scrollHeight;
}

function fail(msg) {
  clearInterval(state.timer);
  $("#tip").textContent = msg;
  addLog("错误：" + msg);
  const btn = $("#btnRun");
  btn.disabled = false;
  btn.textContent = "重新生成";
  setBar(100, "失败");
}

/* ---------- init ---------- */
bindDrop($("#dropAr"), $("#fileAr"), $("#nameAr"), "ar");
bindDrop($("#dropLedger"), $("#fileLedger"), $("#nameLedger"), "ledger");
$("#btnRun").addEventListener("click", run);
$("#btnReset").addEventListener("click", () => location.reload());
refreshBtn();
