<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'

type Employee = { id: string; username: string; displayName: string; admin: boolean; active: boolean }
type Session = { token: string; employee: Employee }
type Action = 'create' | 'edit' | 'delete' | 'reset' | 'status' | 'password'

const saved = sessionStorage.getItem('curtain-admin')
const session = ref<Session | null>(saved ? JSON.parse(saved) as Session : null)
const employees = ref<Employee[]>([])
const query = ref('')
const username = ref('')
const displayName = ref('')
const password = ref('')
const currentPassword = ref('')
const busy = ref(false)
const loading = ref(false)
const error = ref('')
const dialogError = ref('')
const notice = ref('')
const modal = ref<HTMLDialogElement>()
const action = ref<Action>('create')
const selected = ref<Employee>()

const visible = computed(() => {
  const term = query.value.trim().toLowerCase()
  return employees.value.filter(person =>
    person.username.includes(term) || person.displayName.toLowerCase().includes(term),
  )
})
const dialogTitle = computed(() => ({
  create: '新建员工',
  edit: '编辑员工',
  delete: '删除员工',
  reset: '重置员工密码',
  status: selected.value?.active ? '停用员工账号' : '启用员工账号',
  password: '修改我的密码',
})[action.value])

async function api<T>(path: string, body?: object, method = body ? 'POST' : 'GET'): Promise<T> {
  const headers = new Headers()
  if (session.value) headers.set('Authorization', 'Bearer ' + session.value.token)
  if (body) headers.set('Content-Type', 'application/json')
  let response: Response
  try {
    response = await fetch('/api' + path, {
      method,
      headers,
      body: body ? JSON.stringify(body) : undefined,
    })
  } catch {
    throw new Error('无法连接服务，请稍后重试')
  }
  if (!response.ok) {
    const data = await response.json().catch(() => ({})) as { message?: string }
    if (response.status === 401 && session.value) clearSession()
    throw new Error(data.message || '操作失败，请稍后重试')
  }
  return response.status === 204 ? undefined as T : await response.json() as T
}

function clearSession() {
  session.value = null
  sessionStorage.removeItem('curtain-admin')
  employees.value = []
  password.value = ''
  modal.value?.close()
}

function message(cause: unknown) {
  return cause instanceof Error ? cause.message : '操作失败，请稍后重试'
}

async function login() {
  busy.value = true
  notice.value = ''
  error.value = ''
  try {
    const login = await api<Session>('/session', { username: username.value, password: password.value })
    session.value = login
    if (!login.employee.admin) {
      try {
        await api('/session/logout', {})
      } finally {
        clearSession()
      }
      throw new Error('请使用管理员账号登录')
    }
    sessionStorage.setItem('curtain-admin', JSON.stringify(login))
    password.value = ''
    await refresh()
  } catch (cause) {
    error.value = message(cause)
  } finally {
    busy.value = false
  }
}

async function refresh() {
  loading.value = true
  error.value = ''
  try {
    employees.value = await api<Employee[]>('/employees')
  } catch (cause) {
    error.value = message(cause)
  } finally {
    loading.value = false
  }
}

async function logout() {
  error.value = ''
  try {
    await api('/session/logout', {})
    clearSession()
    notice.value = ''
  } catch (cause) {
    error.value = message(cause)
  }
}

function openDialog(kind: Action, person?: Employee) {
  action.value = kind
  selected.value = person
  username.value = kind === 'edit' ? person?.username ?? '' : ''
  displayName.value = kind === 'edit' ? person?.displayName ?? '' : ''
  password.value = ''
  currentPassword.value = ''
  notice.value = ''
  dialogError.value = ''
  modal.value?.showModal()
}

async function submit() {
  busy.value = true
  dialogError.value = ''
  const person = selected.value
  try {
    if (action.value === 'create') {
      await api('/employees', { username: username.value, displayName: displayName.value, password: password.value })
      notice.value = '员工已创建'
    } else if (action.value === 'edit' && person) {
      await api('/employees/' + person.id, { username: username.value, displayName: displayName.value }, 'PATCH')
      notice.value = '员工资料已更新'
    } else if (action.value === 'delete' && person) {
      await api('/employees/' + person.id, undefined, 'DELETE')
      notice.value = '员工已删除'
    } else if (action.value === 'reset' && person) {
      await api('/employees/' + person.id + '/password', { password: password.value })
      notice.value = '密码已重置'
    } else if (action.value === 'status' && person) {
      await api('/employees/' + person.id + '/status', { active: !person.active })
      notice.value = '账号状态已更新'
    } else if (action.value === 'password') {
      await api('/session/password', { current: currentPassword.value, password: password.value })
      clearSession()
      notice.value = '密码已修改，请重新登录'
      return
    }
    modal.value?.close()
    await refresh()
  } catch (cause) {
    if (session.value) dialogError.value = message(cause)
    else error.value = message(cause)
  } finally {
    password.value = ''
    currentPassword.value = ''
    busy.value = false
  }
}

onMounted(() => {
  if (session.value) void refresh()
})
</script>

<template>
  <main v-if="!session" class="login">
    <section class="login-panel">
      <div class="brand"><span aria-hidden="true"></span>帘景管理</div>
      <h1>管理员登录</h1>
      <form class="fields" @submit.prevent="login">
        <label>管理员账号<input v-model="username" autocomplete="username" required /></label>
        <label>密码<input v-model="password" type="password" autocomplete="current-password" required /></label>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p v-if="notice" class="notice" role="status">{{ notice }}</p>
        <button class="primary" :disabled="busy">{{ busy ? '登录中…' : '登录' }}</button>
      </form>
    </section>
  </main>

  <div v-else>
    <header class="topbar">
      <div class="topbar-content">
        <div class="brand"><span aria-hidden="true"></span>帘景管理</div>
        <div class="actions">
          <button class="text-button" type="button" @click="openDialog('password')">修改密码</button>
          <button class="text-button" type="button" @click="logout">退出</button>
        </div>
      </div>
    </header>
    <main class="workspace">
      <div class="page-title">
        <h1>员工管理</h1>
        <button type="button" class="primary" @click="openDialog('create')">新建员工</button>
      </div>
      <div class="panel">
        <div class="toolbar">
          <input v-model="query" type="search" aria-label="搜索员工" placeholder="搜索姓名或账号" />
          <span>{{ visible.length }} 位员工</span>
        </div>
        <p v-if="error" class="feedback error" role="alert">{{ error }} <button type="button" @click="refresh">重试</button></p>
        <p v-if="notice" class="feedback notice" role="status">{{ notice }}</p>
        <div class="table-scroll">
          <table>
            <thead><tr><th>姓名</th><th>账号</th><th>角色</th><th>状态</th><th>操作</th></tr></thead>
            <tbody>
              <tr v-for="person in visible" :key="person.id">
                <td class="name">{{ person.displayName }}</td>
                <td>{{ person.username }}</td>
                <td>{{ person.admin ? '管理员' : '员工' }}</td>
                <td><span class="status" :class="{ active: person.active }">{{ person.active ? '启用' : '停用' }}</span></td>
                <td>
                  <div v-if="!person.admin" class="actions employee-actions">
                    <button type="button" class="text-button" @click="openDialog('edit', person)">编辑</button>
                    <button type="button" class="text-button" @click="openDialog('reset', person)">重置密码</button>
                    <button type="button" class="text-button" :class="{ danger: person.active }" @click="openDialog('status', person)">
                      {{ person.active ? '停用' : '启用' }}
                    </button>
                    <button type="button" class="text-button danger" @click="openDialog('delete', person)">删除</button>
                  </div>
                </td>
              </tr>
              <tr v-if="!visible.length"><td colspan="5" class="empty">{{ loading ? '正在加载…' : '暂无符合条件的员工' }}</td></tr>
            </tbody>
          </table>
        </div>
      </div>
    </main>
    <dialog ref="modal" aria-labelledby="dialog-title" @cancel="busy && $event.preventDefault()">
      <h2 id="dialog-title">{{ dialogTitle }}</h2>
      <form class="fields" @submit.prevent="submit">
        <template v-if="action === 'create' || action === 'edit'">
          <label>姓名<input v-model="displayName" maxlength="60" required /></label>
          <label>员工账号<input v-model="username" autocomplete="off" minlength="3" maxlength="40" required /></label>
        </template>
        <p v-if="selected && action !== 'edit'">{{ selected.displayName }}（{{ selected.username }}）</p>
        <label v-if="action === 'password'">当前密码
          <input v-model="currentPassword" type="password" autocomplete="current-password" required />
        </label>
        <label v-if="action === 'create' || action === 'reset' || action === 'password'">{{ action === 'create' ? '初始密码' : '新密码' }}
          <input v-model="password" type="password" autocomplete="new-password" minlength="8" maxlength="72" required />
        </label>
        <p v-if="dialogError" class="error" role="alert">{{ dialogError }}</p>
        <div class="actions dialog-actions">
          <button type="button" :disabled="busy" @click="modal?.close()">取消</button>
          <button class="primary" :disabled="busy">{{ busy ? '提交中…' : action === 'delete' ? '删除' : '确认' }}</button>
        </div>
      </form>
    </dialog>
  </div>
</template>
