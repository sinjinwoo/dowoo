import { useState } from 'react'
import type { MaskedApiKey, Provider } from '../../api/settings'
import type { ThemePreset, ThemeSettings } from '../../types/settings'
import Drawer from '../ui/Drawer'
import Tabs from '../ui/Tabs'
import ApiSettingsPanel from './ApiSettingsPanel'
import ThemeSettingsPanel from './ThemeSettingsPanel'

export interface SettingsDrawerProps {
  isOpen: boolean
  onClose: () => void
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
  onAddApiKey: (key: string) => void
  onAddApiKeys: (keys: string[]) => void
  onDeleteApiKey: (keyId: string) => void
  theme: ThemeSettings
  onThemeChange: (theme: ThemeSettings) => void
  customThemePresets: ThemePreset[]
  onSaveCustomThemePreset: (name: string) => void
  onDeleteCustomThemePreset: (name: string) => void
}

export default function SettingsDrawer({
  isOpen,
  onClose,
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
  onAddApiKey,
  onAddApiKeys,
  onDeleteApiKey,
  theme,
  onThemeChange,
  customThemePresets,
  onSaveCustomThemePreset,
  onDeleteCustomThemePreset,
}: SettingsDrawerProps) {
  const [activeTab, setActiveTab] = useState('api')

  return (
    <Drawer isOpen={isOpen} onClose={onClose} title="설정" widthClassName="w-96">
      <Tabs
        activeTabId={activeTab}
        onChange={setActiveTab}
        tabs={[
          {
            id: 'api',
            label: 'API',
            content: (
              <ApiSettingsPanel
                provider={provider}
                singleKey={singleKey}
                onProviderChange={onProviderChange}
                onSingleKeyChange={onSingleKeyChange}
                model={model}
                apiKeys={apiKeys}
                modelOrder={modelOrder}
                customModels={customModels}
                onModelChange={onModelChange}
                onModelOrderChange={onModelOrderChange}
                onAddCustomModel={onAddCustomModel}
                onDeleteCustomModel={onDeleteCustomModel}
                onAddKey={onAddApiKey}
                onAddKeys={onAddApiKeys}
                onDeleteKey={onDeleteApiKey}
              />
            ),
          },
          {
            id: 'theme',
            label: '테마',
            content: (
              <ThemeSettingsPanel
                theme={theme}
                onChange={onThemeChange}
                customPresets={customThemePresets}
                onSaveCustomPreset={onSaveCustomThemePreset}
                onDeleteCustomPreset={onDeleteCustomThemePreset}
              />
            ),
          },
        ]}
      />
    </Drawer>
  )
}
