import React from 'react';
import { createRoot } from 'react-dom/client';
import App from './App.jsx';
import { perfMark } from './perf.js';

perfMark('ds:script-start');

const container = document.getElementById('root');
container.textContent = '';
createRoot(container).render(<App />);
