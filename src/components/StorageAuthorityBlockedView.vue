<script setup>
function retry(){
  window.location.reload()
}
</script>

<template>
  <main class="authority-blocked" data-test="p7-storage-authority-blocked" role="main">
    <section role="alert">
      <h1>本地存储暂不可用</h1>
      <p>当前存储权限或数据库状态尚未确认。原有资料和写入保护已保留，不会尝试切换到旧存储。</p>
      <p>请重新检查，或在确认恢复状态后继续使用。</p>
      <button type="button" data-test="p7-storage-authority-retry" @click="retry">
        重新检查
      </button>
    </section>
  </main>
</template>

<style scoped>
.authority-blocked {
  min-height: 100vh;
  display: grid;
  align-items: center;
  justify-items: center;
  padding: 1.5rem;
  background: #f5f7fa;
  color: #273345;
}
section {
  max-width: 30rem;
  padding: 1.8rem;
  background: #fff;
  border: 1px solid #dce3ea;
  border-radius: 1rem;
  text-align: center;
}
h1 { font-size: 1.35rem; margin: 0 0 1rem; }
p { color: #506073; line-height: 1.65; }
button {
  margin-top: 1rem;
  padding: .65rem 1.4rem;
  border: 0;
  border-radius: .65rem;
  background: #2256a1;
  color: white;
  font: inherit;
}
</style>
