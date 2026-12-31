const setupScrollbarStyle = () => {
  const style = document.createElement('style')
  style.innerHTML = `
    * {
      scrollbar-width: thin;
      scrollbar-color: var(--zhimesh-border-strong, #d4d4d8) transparent;
    }
    ::-webkit-scrollbar {
      width: 6px;
      height: 6px;
      background-color: transparent;
    }
    ::-webkit-scrollbar-track {
      background-color: transparent;
    }
    ::-webkit-scrollbar-thumb {
      background-color: var(--zhimesh-border-strong, #d4d4d8);
      border-radius: 999px;
    }
    ::-webkit-scrollbar-thumb:hover {
      background-color: var(--zhimesh-text-3, #71717a);
    }
  `
  document.head.appendChild(style)
}

export default setupScrollbarStyle
