import { defineConfig } from "cf/config";

export default defineConfig({
	worker: {
		name: "tiletype-keyboard",
		compatibilityDate: "2026-12-21",
		workersDev: false,
		assets: {
			notFoundHandling: "404-page",
		},
		domains: [
			"tiletype.halid.dev",
		],
	},
});
