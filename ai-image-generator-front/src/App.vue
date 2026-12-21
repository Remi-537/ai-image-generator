<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'

import UiIcon from './UiIcon.vue'
import ToolWorkspace from './tools/ToolWorkspace.vue'

type Employee = { id: string; username: string; displayName: string; admin: boolean; active: boolean }
type Action = 'create' | 'edit' | 'delete' | 'reset' | 'status' | 'kickout' | 'password'

class ApiError extends Error {
  readonly status: number

  constructor(status: number, message: string) {
    super(message)
    this.status = status
  }
}

const session = ref<Employee | null>(null)
const section = ref<'tools' | 'employees'>('tools')
const toolHome = ref(0)
const restoring = ref(true)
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
  kickout: '踢下线',
  reset: '重置员工密码',
  status: selected.value?.active ? '停用员工账号' : '启用员工账号',
  password: '修改我的密码',
})[action.value])

async function request(path: string, init: RequestInit = {}): Promise<Response> {
  const employee = session.value
  let response: Response
  try {
    response = await fetch(path.startsWith('/api/') ? path : '/api' + path, {
      ...init, credentials: 'same-origin',
    })
  } catch (cause) {
    if (init.signal?.aborted) throw cause
    throw new Error('无法连接服务，请稍后重试')
  }
  if (!response.ok) {
    const data = await response.json().catch(() => ({})) as { message?: string }
    if (response.status === 401 && employee && session.value === employee) {
      clearSession()
      error.value = data.message || '登录已失效，请重新登录'
    }
    throw new ApiError(response.status, data.message || '操作失败，请稍后重试')
  }
  return response
}

async function api<T>(path: string, body?: object, method = body ? 'POST' : 'GET'): Promise<T> {
  const response = await request(path, {
    method,
    headers: body ? { 'Content-Type': 'application/json' } : undefined,
    body: body ? JSON.stringify(body) : undefined,
  })
  return response.status === 204 ? undefined as T : await response.json() as T
}

function clearSession() {
  session.value = null
  employees.value = []
  password.value = ''
  modal.value?.close()
}

function message(cause: unknown) {
  return cause instanceof Error ? cause.message : '操作失败，请稍后重试'
}

async function login() {
  if (restoring.value || busy.value) return
  busy.value = true
  notice.value = ''
  error.value = ''
  try {
    const login = await api<{ employee: Employee }>('/session', { username: username.value, password: password.value })
    session.value = login.employee
    section.value = login.employee.admin ? 'employees' : 'tools'
    password.value = ''
    if (section.value === 'employees') await refresh()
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

function showEmployees() {
  section.value = 'employees'
  void refresh()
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
    } else if (action.value === 'kickout' && person) {
      await api('/employees/' + person.id + '/kickout', undefined, 'POST')
      notice.value = '该员工的设备已下线'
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
    if (section.value === 'employees') await refresh()
  } catch (cause) {
    if (session.value) dialogError.value = message(cause)
    else error.value = message(cause)
  } finally {
    password.value = ''
    currentPassword.value = ''
    busy.value = false
  }
}

onMounted(async () => {
  sessionStorage.removeItem('curtain-admin')
  try {
    const employee = await api<Employee>('/session')
    session.value = employee
    section.value = employee.admin ? 'employees' : 'tools'
    if (employee.admin) void refresh()
  } catch (cause) {
    if (!(cause instanceof ApiError && cause.status === 401)) error.value = message(cause)
  } finally {
    restoring.value = false
  }
})
</script>

<template>
  <main v-if="!session" class="login">
    <section class="login-panel">
      <div class="brand"><span aria-hidden="true"></span>帘景</div>
      <h1>员工登录</h1>
      <form class="fields" @submit.prevent="login">
        <label>员工账号<input v-model="username" autocomplete="username" required /></label>
        <label>密码<input v-model="password" type="password" autocomplete="current-password" required /></label>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <p v-if="notice" class="notice" role="status">{{ notice }}</p>
        <button class="primary" :disabled="busy || restoring">
          <span v-if="busy || restoring" class="spinner" aria-hidden="true"></span>
          {{ restoring ? '正在连接…' : busy ? '登录中…' : '登录' }}
        </button>
      </form>
    </section>
  </main>

  <div v-else class="app-shell">
    <aside class="app-sidebar">
      <div class="brand"><span aria-hidden="true"></span>帘景</div>
      <nav class="workspace-nav" aria-label="页面">
        <button type="button" aria-label="工具" title="工具" :aria-current="section === 'tools' ? 'page' : undefined"
          @click="section = 'tools'; toolHome++"><UiIcon name="grid" /><span>工具</span></button>
        <button v-if="session.admin" type="button" aria-label="员工管理" title="员工管理"
          :aria-current="section === 'employees' ? 'page' : undefined" @click="showEmployees">
          <UiIcon name="people" /><span>员工管理</span>
        </button>
      </nav>
      <div class="account-actions">
        <strong :title="session.displayName">{{ session.displayName }}</strong>
        <button type="button" aria-label="修改密码" title="修改密码" @click="openDialog('password')">
          <UiIcon name="lock" /><span>修改密码</span>
        </button>
        <button type="button" aria-label="退出" title="退出" @click="logout">
          <UiIcon name="logout" /><span>退出</span>
        </button>
      </div>
    </aside>
    <main v-if="section === 'employees' && session.admin" class="workspace employee-page">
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
                    <button type="button" class="text-button" @click="openDialog('kickout', person)">踢下线</button>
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
    <div v-else class="app-content">
      <p v-if="error" class="app-error error" role="alert">{{ error }}</p>
      <ToolWorkspace :key="toolHome" :request="request" :employee-id="session.id" />
    </div>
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
