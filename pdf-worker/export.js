const EXPORT_CHUNK_SIZE = 768 * 1024;

function arrayBufferChunkToBase64(bytes, start, end) {
	let binary = '';
	const step = 0x8000;
	for (let i = start; i < end; i += step) {
		binary += String.fromCharCode.apply(null, bytes.subarray(i, Math.min(i + step, end)));
	}
	return btoa(binary);
}

const exportAnnotatedPdf = (requestId, pdfFileUrl, annotationsJson) => {
	return async () => {
		try {
			const data = await fetchLocal(pdfFileUrl);
			const annotations = JSON.parse(annotationsJson);
			const pdfWorker = window.pdfWorker(pdfWorkerURL, pdfReaderCMapsURL, pdfReaderStandardFontsURL);
			const resultBuf = await pdfWorker.export(data, annotations);
			const bytes = new Uint8Array(resultBuf);
			let chunkCount = 0;
			for (let start = 0; start < bytes.length; start += EXPORT_CHUNK_SIZE) {
				const end = Math.min(start + EXPORT_CHUNK_SIZE, bytes.length);
				sendToPort("exportChunk", { requestId, index: chunkCount, bytes: arrayBufferChunkToBase64(bytes, start, end) });
				chunkCount++;
			}
			sendToPort("exportResult", { requestId, chunkCount });
		} catch (error) {
			sendToPort("exportError", { requestId, message: error?.message ?? 'Failed to export PDF' });
		}
	}
}

window.exportAnnotatedPdf = function (requestId, pdfFileUrl, annotationsJson) {
	(async function () {
		await exportAnnotatedPdf(requestId, pdfFileUrl, annotationsJson)();
	})();
}