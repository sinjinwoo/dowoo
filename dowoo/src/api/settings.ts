import { apiDelete, apiGet, apiPost, apiPut } from './client'
import type { ThemeSettings, ThemePreset } from '../types/settings'

export interface MaskedApiKey {
  id: string
  masked: string
  order: number
}

export type Provider = 'gemini' | 'openai' | 'claude'
// 키 하나만 쓰는 프로바이더
export type SingleKeyProvider = Exclude<Provider, 'gemini'>

export interface ApiSettingsResponse {
  provider: Provider
  openaiKey: string | null
  claudeKey: string | null
  model: string | null
  thinkingBudget: number | null
  modelOrder: string[]
  customModels: string[]
  apiKeys: MaskedApiKey[]
}

export const getApiSettings = () => apiGet<ApiSettingsResponse>('/api/v1/settings/api')

export const listProviderModels = (provider: Provider) =>
  apiGet<{ id: string; name: string }[]>(`/api/v1/settings/api/provider/${provider}/models`)

// modelOrder를 생략하면(undefined) 서버가 기존에 저장된 순서를 그대로 두고, 빈 배열이면 기본 순서로 되돌린다 - model만 바꾸는
// 요청(BadgeSelect onChange)이 매번 순서까지 같이 안 보내도 커스텀 순서가 초기화되지 않는다.
export const saveModelSettings = (model: string, thinkingBudget?: number, modelOrder?: string[]) =>
  apiPut<ApiSettingsResponse>('/api/v1/settings/api', { model, thinkingBudget, modelOrder })

export const addCustomModel = (model: string) =>
  apiPut<ApiSettingsResponse>(`/api/v1/settings/api/models/${encodeURIComponent(model)}`, {})

export const deleteCustomModel = (model: string) =>
  apiDelete<ApiSettingsResponse>(`/api/v1/settings/api/models/${encodeURIComponent(model)}`)

// 프로바이더를 바꾸면 서버가 model을 자동(기본 모델)으로 되돌린다.
export const saveProvider = (provider: Provider) =>
  apiPut<ApiSettingsResponse>(`/api/v1/settings/api/provider/${provider}`, {})

export const saveSingleKey = (provider: SingleKeyProvider, apiKey: string) =>
  apiPut<ApiSettingsResponse>(`/api/v1/settings/api/${provider}-key`, { apiKey })

export const deleteSingleKey = (provider: SingleKeyProvider) =>
  apiDelete<ApiSettingsResponse>(`/api/v1/settings/api/${provider}-key`)

export const addApiKey = (apiKey: string) =>
  apiPost<ApiSettingsResponse>('/api/v1/settings/api/keys', { apiKey })

export const addApiKeys = (apiKeys: string[]) =>
  apiPost<ApiSettingsResponse>('/api/v1/settings/api/keys/bulk', { apiKeys })

export const deleteApiKey = (keyId: string) => apiDelete(`/api/v1/settings/api/keys/${keyId}`)

export const getTheme = () => apiGet<ThemeSettings>('/api/v1/settings/theme')

export const saveTheme = (theme: ThemeSettings) => apiPut<ThemeSettings>('/api/v1/settings/theme', theme)

export const listThemePresets = () => apiGet<ThemePreset[]>('/api/v1/settings/theme/presets')

export const saveThemePreset = (preset: ThemePreset) =>
  apiPost<ThemePreset>('/api/v1/settings/theme/presets', preset)

export const deleteThemePreset = (name: string) =>
  apiDelete(`/api/v1/settings/theme/presets/${encodeURIComponent(name)}`)
