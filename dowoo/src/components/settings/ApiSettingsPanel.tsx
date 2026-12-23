import { useEffect, useState } from 'react'
import { listProviderModels, type MaskedApiKey, type Provider } from '../../api/settings'
import BadgeSelect, { type BadgeSelectOption } from '../ui/BadgeSelect'
import Button from '../ui/Button'
import ModelOrderList from './ModelOrderList'

export interface ApiSettingsPanelProps {
  provider: Provider
  singleKey: string | null
  onProviderChange: (provider: Provider) => Promise<void>
  // 빈 문자열이면 저장된 키를 삭제한다.
  onSingleKeyChange: (key: string) => Promise<void>
  model: string
  apiKeys: MaskedApiKey[]
  modelOrder: string[]
  customModels: string[]
  onModelChange: (model: string) => Promise<void>
  onModelOrderChange: (order: string[]) => Promise<void>
  onAddCustomModel: (model: string) => Promise<void>
  onDeleteCustomModel: (model: string) => Promise<void>
  onAddKey: (key: string) => void
  onAddKeys: (keys: string[]) => void
  onDeleteKey: (keyId: string) => void
}

// 2026-07-23: gemini-3.5-flash-lite, gemini-3.6-flash 추가(둘 다 무료 티어 제공 확인).
// 2026-11-13: gemini-4-hydrogen, gemini-3.8-flash 추가(공식 가격 문서에서 무료 티어 확인). 실제 API에서 404가
// 나는 gemini-3-flash-preview·gemini-3.1-pro와 지원 종료 예정인 gemini-2.5-flash 제거, 유료 모델은 Gemini 4
// Carbon/Argon으로 교체(DefaultModelOrder.MODELS 참고).
// "자동"을 고르면 서버가 modelOrder(아래 드래그 리스트로 커스텀 가능, 기본값은
// DefaultModelOrder.MODELS)를 순서대로(키 로테이션을 모델마다 전부 소진한 뒤) 시도한다.
// 특정 모델을 고르면 그 모델만 시도하고 실패하면 끝(Pro 계열은 자동 목록에 없으므로 직접
// 선택하거나 아래 자동 목록에 직접 추가해야 사용된다).
const modelOptions: BadgeSelectOption[] = [
  { value: '', label: '자동 (무료 모델 순서대로 시도)' },
  { value: 'gemini-4-hydrogen', label: 'Gemini 4 Hydrogen', badge: { text: '무료', tone: 'free' } },
  { value: 'gemini-3.8-flash', label: 'Gemini 3.8 Flash', badge: { text: '무료', tone: 'free' } },
  { value: 'gemini-3.6-flash', label: 'Gemini 3.6 Flash', badge: { text: '무료', tone: 'free' } },
  { value: 'gemini-3.5-flash-lite', label: 'Gemini 3.5 Flash Lite', badge: { text: '무료', tone: 'free' } },
  { value: 'gemini-3.1-flash-lite', label: 'Gemini 3.1 Flash Lite', badge: { text: '무료', tone: 'free' } },
  { value: 'gemini-3.5-flash', label: 'Gemini 3.5 Flash', badge: { text: '무료', tone: 'free' } },
  { value: 'gemini-2.5-flash-lite', label: 'Gemini 2.5 Flash Lite', badge: { text: '무료', tone: 'free' } },
  { value: 'gemini-4-carbon', label: 'Gemini 4 Carbon', badge: { text: '유료', tone: 'paid' } },
  { value: 'gemini-4-argon', label: 'Gemini 4 Argon', badge: { text: '유료', tone: 'paid' } },
  { value: 'gemini-2.5-pro', label: 'Gemini 2.5 Pro', badge: { text: '유료', tone: 'paid' } },
]

const providerOptions: BadgeSelectOption<Provider>[] = [
  { value: 'gemini', label: 'Google Gemini' },
  { value: 'openai', label: 'OpenAI GPT' },
  { value: 'claude', label: 'Anthropic Claude' },
]

// OpenAI는 무료 티어가 없다. ''(기본)이면 서버가 gpt-6-luna를 쓴다(TranslateService.DEFAULT_OPENAI_MODEL).
// reasoning.effort=none을 거부하는 모델(gpt-6.2 계열 등)은 openai_client.py가 low로 다시 보낸다.
// Claude는 ''(기본)이면 서버가 claude-sonnet-5-6을 쓴다(TranslateService.DEFAULT_SINGLE_KEY_MODELS).
// 참고: Haiku 5.5는 2026-12-10 실측에서 번역 대신 원문을 간체로 바꿔 돌려줬다.
const claudeModelOptions: BadgeSelectOption[] = [{ value: '', label: '기본 (Claude Sonnet 5.6)' }]

const openaiModelOptions: BadgeSelectOption[] = [
  { value: '', label: '기본 (GPT-6 Luna, 가장 저렴)' },
  { value: 'gpt-5.6-luna', label: 'GPT-5.6 Luna', badge: { text: '유료', tone: 'paid' } },
  { value: 'gpt-6.1-terra', label: 'GPT-6.1 Terra', badge: { text: '유료', tone: 'paid' } },
]

export default function ApiSettingsPanel({
  provider,
  singleKey,
  onProviderChange,
  onSingleKeyChange,
  model,
  apiKeys,
  modelOrder,
  customModels,
  onModelChange,
  onModelOrderChange,
  onAddCustomModel,
  onDeleteCustomModel,
  onAddKey,
  onAddKeys,
  onDeleteKey,
}: ApiSettingsPanelProps) {
  const [newKeyInput, setNewKeyInput] = useState('')
  const [bulkKeyInput, setBulkKeyInput] = useState('')
  const [newModelInput, setNewModelInput] = useState('')
  const [singleKeyInput, setSingleKeyInput] = useState('')
  const [savingModel, setSavingModel] = useState(false)
  const [modelError, setModelError] = useState('')

  const [fetched, setFetched] = useState<{ provider: Provider; models: BadgeSelectOption[]; error: string } | null>(null)

  const hasKey = provider === 'gemini' ? apiKeys.length > 0 : !!singleKey
  useEffect(() => {
    if (!hasKey) return
    let cancelled = false
    listProviderModels(provider)
      .then((models) => {
        if (cancelled) return
        setFetched({ provider, models: models.map(({ id, name }) => ({ value: id, label: name })), error: '' })
      })
      .catch((error) => {
        if (cancelled) return
        const message = error instanceof Error ? error.message : '모델 목록을 불러오지 못했습니다.'
        setFetched({ provider, models: [], error: message })
      })
    return () => {
      cancelled = true
    }
  }, [provider, hasKey, singleKey, apiKeys.length])

  // 고정 목록(무료/유료 배지 포함)을 앞에 두고, 저장된 키로 불러온 나머지 모델을 뒤에 붙인다.
  const current = hasKey && fetched?.provider === provider ? fetched : null
  const fixedOptions =
    provider === 'openai' ? openaiModelOptions : provider === 'claude' ? claudeModelOptions : modelOptions
  const baseOptions = [
    ...fixedOptions,
    ...(current?.models ?? []).filter(({ value }) => !fixedOptions.some((option) => option.value === value)),
  ]
  const addedModels = customModels.filter((id) => !baseOptions.some((option) => option.value === id))
  const selectableModels = [...baseOptions, ...addedModels.map((id) => ({ value: id, label: id }))]
  if (model && !selectableModels.some((option) => option.value === model)) {
    selectableModels.push({ value: model, label: model })
  }

  const saveModelChange = async (save: () => Promise<void>) => {
    if (savingModel) return
    setSavingModel(true)
    setModelError('')
    try {
      await save()
    } catch (error) {
      setModelError(error instanceof Error ? error.message : '모델 설정을 저장하지 못했습니다.')
    } finally {
      setSavingModel(false)
    }
  }

  const handleAddModel = () => {
    const id = newModelInput.trim().replace(/^models\//, '')
    if (!/^[a-zA-Z0-9][a-zA-Z0-9._-]{0,99}$/.test(id)) {
      setModelError('모델 ID는 영문 또는 숫자로 시작하고, 영문·숫자·점·밑줄·하이픈을 최대 100자까지 입력할 수 있습니다.')
      return
    }
    if (baseOptions.some((option) => option.value === id) || addedModels.includes(id)) {
      setModelError('이미 목록에 있는 모델입니다.')
      return
    }
    void saveModelChange(async () => {
      await onAddCustomModel(id)
      setNewModelInput('')
    })
  }

  const handleAdd = () => {
    const key = newKeyInput.trim()
    if (!key) return
    onAddKey(key)
    setNewKeyInput('')
  }

  const handleBulkAdd = () => {
    const keys = bulkKeyInput
      .split('\n')
      .map((line) => line.trim())
      .filter(Boolean)
    if (keys.length === 0) return
    onAddKeys(keys)
    setBulkKeyInput('')
  }

  const handleSaveSingleKey = () => {
    const key = singleKeyInput.trim()
    if (!key) return
    void saveModelChange(async () => {
      await onSingleKeyChange(key)
      setSingleKeyInput('')
    })
  }

  return (
    <div className="space-y-4">
      <BadgeSelect<Provider>
        label="번역 프로바이더"
        value={provider}
        options={providerOptions}
        disabled={savingModel}
        onChange={(next) => {
          if (next !== provider) void saveModelChange(() => onProviderChange(next))
        }}
      />

      {provider !== 'gemini' ? (
        <div>
          <label htmlFor="single-key" className="mb-1 block text-sm text-gray-700 dark:text-gray-300">
            {provider === 'claude' ? 'Claude' : 'OpenAI'} API 키 (유료라 키 하나만 사용)
          </label>
          {singleKey && (
            <div className="mb-2 flex items-center justify-between gap-2 rounded-lg border border-gray-300 px-3 py-2 font-mono text-xs text-gray-900 dark:border-gray-700 dark:bg-gray-800 dark:text-gray-100">
              <span className="min-w-0 flex-1 truncate">{singleKey}</span>
              <button
                type="button"
                disabled={savingModel}
                onClick={() => void saveModelChange(() => onSingleKeyChange(''))}
                aria-label="API 키 삭제"
                className="shrink-0 text-gray-400 hover:text-red-500 disabled:opacity-50 dark:text-gray-500 dark:hover:text-red-400"
              >
                삭제
              </button>
            </div>
          )}
          <div className="flex gap-2">
            <input
              id="single-key"
              type="text"
              value={singleKeyInput}
              disabled={savingModel}
              onChange={(e) => setSingleKeyInput(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === 'Enter') handleSaveSingleKey()
              }}
              placeholder={singleKey ? '새 키로 교체' : provider === 'claude' ? 'sk-ant-...' : 'sk-...'}
              className="min-w-0 flex-1 rounded-lg border border-gray-300 px-3 py-2 font-mono text-xs text-gray-900 dark:border-gray-700 dark:bg-gray-800 dark:text-gray-100"
            />
            <Button onClick={handleSaveSingleKey} disabled={savingModel || !singleKeyInput.trim()}>
              저장
            </Button>
          </div>
        </div>
      ) : (
        <>
          <div>
            <span className="mb-1 block text-sm text-gray-700 dark:text-gray-300">
              등록된 Gemini API 키 (순서대로 자동 로테이션)
            </span>
            {apiKeys.length === 0 ? (
              <p className="text-xs text-gray-400">등록된 키가 없습니다. 아래에서 추가해주세요.</p>
            ) : (
              <ul className="space-y-1">
                {apiKeys.map((key) => (
                  <li
                    key={key.id}
                    className="flex items-center justify-between gap-2 rounded-lg border border-gray-300 px-3 py-2 font-mono text-xs text-gray-900 dark:border-gray-700 dark:bg-gray-800 dark:text-gray-100"
                  >
                    <span className="min-w-0 flex-1 truncate">{key.masked}</span>
                    <button
                      type="button"
                      onClick={() => onDeleteKey(key.id)}
                      aria-label="키 삭제"
                      className="shrink-0 text-gray-400 hover:text-red-500 dark:text-gray-500 dark:hover:text-red-400"
                    >
                      삭제
                    </button>
                  </li>
                ))}
              </ul>
            )}
          </div>

          <label className="block">
            <span className="mb-1 block text-sm text-gray-700 dark:text-gray-300">새 API 키 추가</span>
            <div className="flex gap-2">
              <input
                type="text"
                value={newKeyInput}
                onChange={(e) => setNewKeyInput(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === 'Enter') handleAdd()
                }}
                placeholder="AIzaSy..."
                className="w-full rounded-lg border border-gray-300 px-3 py-2 font-mono text-xs text-gray-900 dark:border-gray-700 dark:bg-gray-800 dark:text-gray-100"
              />
              <Button onClick={handleAdd}>추가</Button>
            </div>
          </label>

          <label className="block">
            <span className="mb-1 block text-sm text-gray-700 dark:text-gray-300">
              API 키 여러 개 한 번에 추가 (줄바꿈으로 구분)
            </span>
            <textarea
              value={bulkKeyInput}
              onChange={(e) => setBulkKeyInput(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === 'Enter' && (e.metaKey || e.ctrlKey)) handleBulkAdd()
              }}
              placeholder={'AIzaSy...\nAIzaSy...\nAIzaSy...'}
              rows={3}
              className="w-full resize-y rounded-lg border border-gray-300 px-3 py-2 font-mono text-xs text-gray-900 dark:border-gray-700 dark:bg-gray-800 dark:text-gray-100"
            />
            <Button className="mt-2 w-full" onClick={handleBulkAdd}>
              한 번에 추가
            </Button>
          </label>
        </>
      )}

      <BadgeSelect
        label="번역 모델"
        value={model}
        options={selectableModels}
        disabled={savingModel}
        onChange={(next) => void saveModelChange(() => onModelChange(next))}
      />
      {current?.error && (
        <p role="alert" className="text-xs text-red-600 dark:text-red-400">{current.error}</p>
      )}

      <div>
        <label htmlFor="custom-model-id" className="mb-1 block text-sm text-gray-700 dark:text-gray-300">
          모델 ID 추가
        </label>
        <div className="flex gap-2">
          <input
            id="custom-model-id"
            type="text"
            value={newModelInput}
            disabled={savingModel}
            onChange={(e) => setNewModelInput(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Enter' && !e.nativeEvent.isComposing) handleAddModel()
            }}
            placeholder={provider === 'openai' ? 'gpt-...' : provider === 'claude' ? 'claude-...' : 'gemini-...'}
            className="min-w-0 flex-1 rounded-lg border border-gray-300 px-3 py-2 font-mono text-xs text-gray-900 dark:border-gray-700 dark:bg-gray-800 dark:text-gray-100"
          />
          <Button onClick={handleAddModel} disabled={savingModel || !newModelInput.trim()}>추가</Button>
        </div>
        <p className="mt-1 text-xs text-gray-500 dark:text-gray-400">
          추가한 모델은 직접 선택할 수 있습니다. 사용 중인 모델을 삭제하면 자동으로 전환됩니다.
        </p>
        {modelError && <p role="alert" className="mt-1 text-xs text-red-600 dark:text-red-400">{modelError}</p>}
        {addedModels.length > 0 && (
          <ul className="mt-2 space-y-1">
            {addedModels.map((id) => (
              <li
                key={id}
                className="flex items-center justify-between gap-2 rounded-lg border border-gray-300 px-3 py-2 font-mono text-xs text-gray-900 dark:border-gray-700 dark:bg-gray-800 dark:text-gray-100"
              >
                <span className="min-w-0 break-all">{id}</span>
                <button
                  type="button"
                  disabled={savingModel}
                  onClick={() => void saveModelChange(() => onDeleteCustomModel(id))}
                  aria-label={`${id} 모델 삭제`}
                  className="shrink-0 text-gray-500 hover:text-red-600 disabled:opacity-50 dark:text-gray-400 dark:hover:text-red-400"
                >
                  삭제
                </button>
              </li>
            ))}
          </ul>
        )}
      </div>

      {provider === 'gemini' && (
        <div>
          <span className="mb-1 block text-sm text-gray-700 dark:text-gray-300">
            자동 모드 시도 순서 {model && <span className="text-gray-400">(특정 모델을 선택 중이라 사용되지 않음)</span>}
          </span>
          <ModelOrderList
            order={modelOrder}
            options={selectableModels.filter((option) => option.value)}
            disabled={!!model || savingModel}
            onReorder={(order) => void saveModelChange(() => onModelOrderChange(order))}
          />
        </div>
      )}
    </div>
  )
}
