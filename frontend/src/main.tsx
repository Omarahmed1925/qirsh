import '@fontsource-variable/anybody/wdth.css';
import '@fontsource-variable/instrument-sans/wght.css';
import '@fontsource-variable/alexandria/wght.css';
import '@fontsource-variable/readex-pro/wght.css';
import './tokens.css';
import './app.css';
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { App } from './App';

createRoot(document.getElementById('root')!).render(<StrictMode><App /></StrictMode>);
