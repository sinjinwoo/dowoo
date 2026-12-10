import { useMemo, type CSSProperties } from 'react'
import type { Chapter } from '../../types/novel'
import type { ThemeSettings } from '../../types/settings'
import OriginalParagraph from './OriginalParagraph'
import { alignParagraphs } from './alignParagraphs'
import Spinner from '../ui/Spinner'

export interface ViewerContentProps {
  chapter: Chapter
  theme: ThemeSettings
  displayedTranslatedText?: string
  isTranslating?: boolean
  progress?: number
}

export default function ViewerContent({
  chapter,
  theme,
  displayedTranslatedText,
  isTranslating,
  progress = 0,
}: ViewerContentProps) {
  const translatedText = displayedTranslatedText ?? chapter.translatedText
  const translatedParagraphs = useMemo(() => translatedText.split('\n').filter(Boolean), [translatedText])
  const originalParagraphs = useMemo(() => chapter.originalText.split('\n').filter(Boolean), [chapter.originalText])
  // 번역 중에는 뒷부분 번역이 아직 없어 길이 비율을 맞출 수 없으니 순서대로 짝짓고, 끝나면 길이로 맞춘다.
  const matchedOriginals = useMemo(
    () => (isTranslating ? originalParagraphs : alignParagraphs(originalParagraphs, translatedParagraphs)),
    [isTranslating, originalParagraphs, translatedParagraphs]
  )

  const textStyle: CSSProperties = {
    fontFamily: theme.fontFamily || undefined,
    fontSize: `${theme.fontSize}px`,
    fontWeight: theme.fontWeight,
    lineHeight: theme.lineHeight,
  }

  return (
    <div style={textStyle}>
      {translatedParagraphs.map((translated, i) => (
        <OriginalParagraph
          key={i}
          translatedText={translated}
          originalText={matchedOriginals[i] ?? ''}
          textIndent={theme.textIndent}
          fontSize={theme.fontSize}
        />
      ))}
      {isTranslating && <Spinner label={`번역 중...${Math.round(progress)}%`} />}
    </div>
  )
}