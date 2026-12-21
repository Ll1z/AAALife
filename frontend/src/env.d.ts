/// <reference types="vite/client" />

interface ImportMetaEnv {
  /** 开发代理目标（可选，默认 http://127.0.0.1:8080） */
  readonly VITE_API_TARGET?: string
}

interface ImportMeta {
  readonly env: ImportMetaEnv
}
