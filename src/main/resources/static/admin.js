const tokenKey = 'velora-admin-token';
const tokenInput = document.querySelector('#admin-token');
const loginCard = document.querySelector('#login-card');
const dashboard = document.querySelector('#dashboard');
const productForm = document.querySelector('#product-form');
const messageBox = document.querySelector('#admin-message');
let products = [];
let orders = [];

function cell(value) { const td = document.createElement('td'); td.textContent = value == null ? '' : String(value); return td; }
function button(label, onClick, className = 'table-button') { const el = document.createElement('button'); el.type = 'button'; el.className = className; el.textContent = label; el.addEventListener('click', onClick); return el; }
function currentToken() { return sessionStorage.getItem(tokenKey) || ''; }
async function api(path, options = {}) {
  const response = await fetch(path, { ...options, headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${currentToken()}`, ...(options.headers || {}) } });
  let body = {}; try { body = await response.json(); } catch { /* Some HTTP errors have no JSON response. */ }
  if (response.status === 401) { signOut(); throw new Error('Admin key is invalid or no longer configured.'); }
  if (!response.ok) throw new Error(body.detail || body.message || `Request failed (${response.status}).`);
  return body;
}
function showMessage(text, isError = false) { messageBox.textContent = text; messageBox.hidden = !text; messageBox.classList.toggle('is-error', isError); window.scrollTo({ top: 0, behavior: 'smooth' }); }
function signOut() { sessionStorage.removeItem(tokenKey); dashboard.hidden = true; loginCard.hidden = false; document.querySelector('#logout').hidden = true; }
function fillProductForm(product = null) {
  productForm.reset(); productForm.hidden = false;
  productForm.elements.id.disabled = Boolean(product);
  document.querySelector('#form-title').textContent = product ? 'Edit product' : 'Add a product';
  if (product) for (const key of ['id','name','category','description','details','priceCents','image','badge','stockQuantity','active']) {
    const field = productForm.elements[key]; if (key === 'active') field.checked = product.active; else field.value = product[key] ?? '';
  }
  productForm.scrollIntoView({ behavior: 'smooth', block: 'start' });
}
function renderProducts() {
  const body = document.querySelector('#products-body'); body.replaceChildren();
  for (const product of products) {
    const row = document.createElement('tr');
    const nameCell = cell(product.name); nameCell.append(document.createTextNode(` · ${product.id}`)); row.append(nameCell, cell(product.category), cell(`$${(product.priceCents / 100).toFixed(2)}`), cell(product.stockQuantity), cell(product.active ? 'Yes' : 'Hidden'));
    const actionCell = document.createElement('td'); actionCell.append(button('Edit', () => fillProductForm(product))); row.append(actionCell); body.append(row);
  }
}
function renderOrders() {
  const body = document.querySelector('#orders-body'); body.replaceChildren();
  document.querySelector('#order-count').textContent = orders.length;
  for (const order of orders) {
    const row = document.createElement('tr');
    const detail = document.createElement('div'); detail.className = 'order-ident'; detail.textContent = `${order.id.slice(0, 8)} · ${new Date(order.createdAt).toLocaleString()}`;
    const payment = document.createElement('small'); payment.className = 'state-label'; payment.textContent = order.paymentStatus; detail.append(document.createElement('br'), payment);
    const orderCell = document.createElement('td'); orderCell.append(detail);
    const customer = document.createElement('div'); customer.className = 'order-customer'; customer.textContent = `${order.customerName || 'Customer'} · ${order.customerEmail || 'No email'}`;
    const phone = document.createElement('small'); phone.textContent = order.customerPhone || ''; customer.append(document.createElement('br'), phone);
    const customerCell = document.createElement('td'); customerCell.append(customer);
    const itemText = order.lines.map(item => `${item.quantity} × ${item.name}`).join('\n');
    const itemsCell = cell(itemText); itemsCell.className = 'order-items';
    const totalCell = cell(`${order.currency} ${(order.totalCents / 100).toFixed(2)}`);
    const addressCell = cell(order.shippingAddress); addressCell.className = 'order-address';
    const actionCell = document.createElement('td');
    const status = document.createElement('select'); status.className = 'status-select';
    const steps = order.fulfillmentStatus === 'UNFULFILLED' ? ['PROCESSING'] : order.fulfillmentStatus === 'PROCESSING' ? ['PROCESSING','SHIPPED'] : order.fulfillmentStatus === 'SHIPPED' ? ['SHIPPED','DELIVERED'] : ['DELIVERED'];
    for (const state of steps) { const option = document.createElement('option'); option.value = state; option.textContent = state; status.append(option); }
    status.value = order.fulfillmentStatus;
    const tracking = document.createElement('input'); tracking.className = 'tracking-input'; tracking.maxLength = 160; tracking.placeholder = 'Tracking number'; tracking.value = order.trackingNumber || '';
    const save = button('Save delivery', async () => { save.disabled = true; try { await api(`/api/admin/orders/${order.id}/fulfillment`, { method: 'PATCH', body: JSON.stringify({ status: status.value, trackingNumber: tracking.value }) }); showMessage('Delivery status saved.'); await loadData(); } catch (error) { showMessage(error.message, true); } finally { save.disabled = false; } });
    actionCell.append(status, tracking, save); row.append(orderCell, customerCell, itemsCell, totalCell, addressCell, actionCell); body.append(row);
  }
}
async function loadData() {
  const [productList, orderList] = await Promise.all([api('/api/admin/products'), api('/api/admin/orders')]);
  products = productList; orders = orderList; renderProducts(); renderOrders();
}
async function openDashboard() {
  try { sessionStorage.setItem(tokenKey, tokenInput.value); await loadData(); loginCard.hidden = true; dashboard.hidden = false; document.querySelector('#logout').hidden = false; document.querySelector('#login-error').textContent = ''; }
  catch (error) { sessionStorage.removeItem(tokenKey); document.querySelector('#login-error').textContent = error.message; }
}

document.querySelector('#login-form').addEventListener('submit', event => { event.preventDefault(); openDashboard(); });
document.querySelector('#logout').addEventListener('click', signOut);
document.querySelector('#refresh').addEventListener('click', async () => { try { await loadData(); showMessage('Store data refreshed.'); } catch (error) { showMessage(error.message, true); } });
document.querySelector('#new-product').addEventListener('click', () => fillProductForm());
document.querySelector('#cancel-edit').addEventListener('click', () => { productForm.hidden = true; productForm.reset(); productForm.elements.id.disabled = false; });
productForm.addEventListener('submit', async event => {
  event.preventDefault(); const fields = productForm.elements;
  const product = { id: fields.id.value.trim(), name: fields.name.value.trim(), category: fields.category.value, description: fields.description.value.trim(), details: fields.details.value.trim(), priceCents: Number(fields.priceCents.value), image: fields.image.value.trim(), badge: fields.badge.value.trim(), stockQuantity: Number(fields.stockQuantity.value), active: fields.active.checked };
  try { await api(`/api/admin/products/${encodeURIComponent(product.id)}`, { method: 'PUT', body: JSON.stringify(product) }); productForm.hidden = true; productForm.reset(); productForm.elements.id.disabled = false; showMessage('Product and inventory saved.'); await loadData(); }
  catch (error) { showMessage(error.message, true); }
});

if (currentToken()) { tokenInput.value = currentToken(); openDashboard(); }
