<script setup lang="ts">
import { user, browserSession } from '../api'
import { permissions, spaceName, time } from '../domain'
const session = user.value!
</script>
<template>
  <section class="panel">
    <div class="spread">
      <h2>身份与权限</h2>
      <a v-if="browserSession" class="link" href="../account.html?from=admin">账号安全与在线会话 →</a>
    </div>
    <dl>
      <dt>当前账号</dt>
      <dd>{{ session.actor }}</dd>
      <dt>所属租户</dt>
      <dd>{{ session.tenant }}</dd>
      <dt>目录管理员</dt>
      <dd>{{ session.administrator ? '是' : '否' }}</dd>
      <dt>目录版本</dt>
      <dd>{{ user?.revision }}</dd>
      <dt>生效角色</dt>
      <dd>{{ session.access.roles.join('、') || '无' }}</dd>
      <dt>业务权限</dt>
      <dd>{{ session.access.permissions.map((p) => permissions[p]).join('、') || '无' }}</dd>
      <dt>授权空间</dt>
      <dd>{{ session.access.spaces.map(spaceName).join('、') || '无' }}</dd>
      <dt>发布空间</dt>
      <dd>{{ session.access.publicationSpaces.map(spaceName).join('、') || '无' }}</dd>
      <dt>历史边界</dt>
      <dd>
        {{ Date.parse(session.access.historyAfter) > 0 ? time(session.access.historyAfter) : '无收权记录' }}
      </dd>
    </dl>
    <p class="hint">历史边界之前的会话与轨迹无法再读取。若菜单缺失，请联系租户管理员核对角色和部门状态。</p>
  </section>
</template>
