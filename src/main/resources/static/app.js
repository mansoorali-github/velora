const { createApp } = Vue;
createApp({
  data: () => ({ products: [], selectedProduct: null, activeCategory: 'ALL', categories: ['ALL','FURNITURE','LIGHTING','OBJECTS','TEXTILES'], cart: JSON.parse(localStorage.getItem('velora-cart-v2') || '[]'), wishlist: JSON.parse(localStorage.getItem('velora-wish') || '[]'), cartOpen: false, orderConfirmed: false, searchOpen: false, menuOpen: false, query: '', toast: '', toastTimer: null, checkoutEmail: '', customerSmsOptIn: false, checking: false, checkoutError: '', newsletterEmail: '', subscribed: false, orderNotice: '' }),
  computed: {
    filteredProducts() { const q = this.query.toLowerCase().trim(); return this.products.filter(p => (this.activeCategory === 'ALL' || p.category === this.activeCategory) && (!q || `${p.name} ${p.category} ${p.description}`.toLowerCase().includes(q))); },
    cartCount() { return this.cart.reduce((sum, p) => sum + p.quantity, 0); },
    subtotal() { return this.cart.reduce((sum, p) => sum + p.priceCents * p.quantity, 0); }
  },
  methods: {
    money(cents) { return new Intl.NumberFormat('en-US', { style: 'currency', currency: 'USD', maximumFractionDigits: 0 }).format(cents / 100); },
    saveCart() { localStorage.setItem('velora-cart-v2', JSON.stringify(this.cart)); },
    openProduct(product) { this.selectedProduct = product; },
    addToCart(product) { if (product.stockQuantity < 1) { this.showToast('This item is currently sold out'); return; } const found = this.cart.find(p => p.id === product.id); if (found && found.quantity >= Math.min(product.stockQuantity, 10)) { this.showToast('You have added all currently available stock'); return; } if (found) found.quantity += 1; else this.cart.push({ ...product, quantity: 1 }); this.orderConfirmed = false; this.checkoutError = ''; this.saveCart(); this.showToast(`${product.name} added to your bag`); },
    addSelectedToCart() { if (!this.selectedProduct) return; this.addToCart(this.selectedProduct); this.selectedProduct = null; this.cartOpen = true; },
    confirmOrder() { if (!this.cart.length) return; this.orderConfirmed = true; this.checkoutError = ''; },
    changeQuantity(id, delta) { const item = this.cart.find(p => p.id === id); if (!item) return; item.quantity += delta; if (item.quantity < 1) this.removeItem(id); else { item.quantity = Math.min(item.quantity, 10); this.orderConfirmed = false; this.saveCart(); } },
    removeItem(id) { this.cart = this.cart.filter(p => p.id !== id); this.orderConfirmed = false; this.saveCart(); },
    toggleWish(id) { this.wishlist = this.wishlist.includes(id) ? this.wishlist.filter(x => x !== id) : [...this.wishlist, id]; localStorage.setItem('velora-wish', JSON.stringify(this.wishlist)); },
    showToast(message) { this.toast = message; clearTimeout(this.toastTimer); this.toastTimer = setTimeout(() => this.toast = '', 2400); },
    async checkout() { if (!this.orderConfirmed) return; this.checking = true; this.checkoutError = ''; try { const response = await fetch('/api/checkout', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ email: this.checkoutEmail, smsOptIn: this.customerSmsOptIn, items: this.cart.map(({ id, quantity }) => ({ id, quantity })) }) }); const result = await response.json().catch(() => ({})); if (!response.ok) throw new Error(result.message || result.detail || 'Checkout is not available right now.'); if (!result.url) throw new Error('Secure checkout could not be opened. Please try again.'); window.location.href = result.url; } catch (e) { this.checkoutError = e.message || 'Could not connect. Please try again.'; this.checking = false; } },
    async subscribe() { try { const response = await fetch('/api/newsletter', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ email: this.newsletterEmail }) }); const result = await response.json(); if (!response.ok) throw new Error(result.message); this.subscribed = true; this.newsletterEmail = ''; } catch (e) { this.showToast(e.message || 'Could not subscribe right now.'); } }
  },
  async mounted() {
    try { const response = await fetch('/api/products'); this.products = await response.json(); } catch { this.orderNotice = 'We are having trouble loading the collection. Please refresh in a moment.'; }
    const params = new URLSearchParams(window.location.search);
    if (params.get('order') === 'success') { this.orderNotice = 'Thank you for your order! Your payment is confirmed. A receipt is on its way.'; this.cart = []; this.saveCart(); history.replaceState({}, '', '/'); }
    if (params.get('order') === 'cancelled') { this.orderNotice = 'Checkout paused. Your bag is right where you left it.'; history.replaceState({}, '', '/'); }
    if (this.orderNotice) setTimeout(() => this.orderNotice = '', 6500);
  }
}).mount('#app');
