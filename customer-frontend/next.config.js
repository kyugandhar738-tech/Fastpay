/** @type {import('next').NextConfig} */
const nextConfig = {
  reactStrictMode: true,
  webpack: (config, { dev }) => {
    if (dev) {
      // Avoid OneDrive file-locking EBUSY errors on persistent webpack pack files
      config.cache = false;
    }
    return config;
  },
};

module.exports = nextConfig;
